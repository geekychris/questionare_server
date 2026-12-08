#!/usr/bin/env python3
"""Loads the event-feedback example end to end (SURVEY-6). Python 3 standard library only.

    survey -> recipient list -> campaign -> personal links -> 200 answers from the links (no account)
           -> warehouse sink (Trino) -> LabelHive sentiment + topic jobs -> labellers -> labels back -> labels in Trino

Steps (each prints "OK <what>=<n>" lines, and is safe to run again; state is kept in out/state.json):
  1 survey from survey.json, published            5 LabelHive jobs (sentiment, topic) and 400 units each, 40 of them gold
  2 recipient list (200) and campaign             6 simulated labellers (or the gold set), 3 judgments per unit
  3 personal links, one per recipient             7 labels pulled back (out/labels.csv) and loaded into Trino
  4 200 answers submitted through those links     8 the warehouse queries (queries.sql), counts checked

Configuration (environment; the defaults are the local docker compose stack, see docs/EXAMPLE.md):
  SURVEY_URL      http://localhost:18007      SURVEY_TOKEN     an API token of the survey service (API_TOKENS)  [required]
  TRINO_URL       http://localhost:18080      LABELHIVE_URL    http://localhost:18010
  LABELHIVE_TOKEN a SERVICE token; when unset, one is minted with the debug-profile admin (LABELHIVE_ADMIN, default "demo")
Options: --labellers simulate|gold|none   --jobs-name SUFFIX (a second pair of jobs)   --assert (exit 1 if a count is off)
"""
import argparse
import csv
import hashlib
import io
import json
import os
import random
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import run_queries as trino  # noqa: E402

SENTIMENTS = ["positive", "negative", "mixed", "off_topic"]
TOPICS = ["keynotes", "workshops", "networking", "venue", "food", "schedule", "speakers", "tools_demos"]
TOPIC_CHOICES = TOPICS + ["none"]
FIELDS = ["liked", "improve"]
WORKERS = ["alice", "bob", "carol"]      # seeded by LabelHive's debug profile
JUDGMENTS = 3
LABELLER_ACCURACY = 0.85
GOLD_SOURCE_SEED = 20261206


class ApiError(Exception):
    def __init__(self, method, url, status, body):
        super().__init__("%s %s -> HTTP %s %s" % (method, url, status, (body or "")[:300].replace("\n", " ")))
        self.status = status
        self.body = body


class Checks:
    """Counts asserted by the example; with --assert a wrong one makes the run fail."""

    def __init__(self, strict):
        self.strict, self.failed = strict, []

    def eq(self, what, actual, expected):
        ok = actual == expected
        print("%s %s=%s%s" % ("OK" if ok else "FAIL", what, actual, "" if ok else " (expected %s)" % (expected,)))
        if not ok:
            self.failed.append(what)

    def at_least(self, what, actual, floor):
        ok = actual >= floor
        print("%s %s=%s%s" % ("OK" if ok else "FAIL", what, actual, "" if ok else " (expected at least %s)" % (floor,)))
        if not ok:
            self.failed.append(what)

    def note(self, what, value):
        print("OK %s=%s" % (what, value))


# ------------------------------------------------------------------ http

def call(method, url, body=None, headers=None, timeout=120, ok=(200, 201, 202)):
    """One HTTP call; returns (status, headers, text). Raises ApiError for a status not in ok."""
    data = None
    h = dict(headers or {})
    if body is not None:
        if isinstance(body, (dict, list)):
            data = json.dumps(body).encode("utf-8")
            h.setdefault("Content-Type", "application/json")
        elif isinstance(body, str):
            data = body.encode("utf-8")
        else:
            data = body
    req = urllib.request.Request(url, data=data, method=method, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            status, hdrs, text = r.status, r.headers, r.read().decode("utf-8")
    except urllib.error.HTTPError as e:
        status, hdrs, text = e.code, e.headers, e.read().decode("utf-8", "replace")
    except urllib.error.URLError as e:
        raise ApiError(method, url, "unreachable", str(e.reason))
    if status not in ok:
        raise ApiError(method, url, status, text)
    return status, hdrs, text


def jcall(*a, **kw):
    status, hdrs, text = call(*a, **kw)
    return status, hdrs, (json.loads(text) if text.strip() else None)


class Survey:
    """The survey service: authors use an API token (CS-279's sign-in is for people in a browser)."""

    def __init__(self, base, token):
        self.base = base.rstrip("/")
        self.h = {"Authorization": "Bearer " + token}

    def get(self, path, **kw):
        return jcall("GET", self.base + path, headers=self.h, **kw)

    def post(self, path, body=None, **kw):
        return jcall("POST", self.base + path, body=body, headers=self.h, **kw)

    def pages(self, path):
        """Cursor-paged export (X-Next-Cursor); yields the text of each page."""
        after = 0
        while True:
            sep = "&" if "?" in path else "?"
            _, hdrs, text = call("GET", "%s%s%slimit=500&after=%s" % (self.base, path, sep, after), headers=self.h)
            yield text
            after = (hdrs.get("X-Next-Cursor") or "").strip()
            if not after:
                return


class LabelHive:
    def __init__(self, base, token=None, admin="demo"):
        self.base, self.token, self.admin = base.rstrip("/"), token, admin

    def svc(self):
        return {"Authorization": "Bearer " + self.token}

    def as_user(self, name):
        return {"X-User-Id": name}

    def mint_token(self):
        _, _, doc = jcall("POST", self.base + "/api/tokens", body={"name": "event-feedback-example"}, headers=self.as_user(self.admin))
        self.token = doc["token"]
        return self.token


# ------------------------------------------------------------------ dataset

def read_csv(name):
    with open(os.path.join(HERE, name), encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def read_responses():
    with open(os.path.join(HERE, "responses.jsonl"), encoding="utf-8") as f:
        return [json.loads(line) for line in f if line.strip()]


def truth_by_text(rows):
    """text -> (sentiment, topics). The generator makes the truth a function of the text; fail loudly if not."""
    out = {}
    for r in rows:
        for f in FIELDS:
            t = r["_truth"][f]
            v = (t["sentiment"], tuple(t["topics"]) or ("none",))
            if out.setdefault(r[f], v) != v:
                raise SystemExit("the same text has two truth labels: %r" % r[f])
    return out


def option_codes(survey_doc, qid):
    for s in survey_doc["sections"]:
        for q in s["questions"]:
            if q["qid"] == qid:
                return {o["text"]: o.get("value", o["text"]) for o in q["options"]}
    raise KeyError(qid)


def submission_body(form, row):
    """The body of POST /r/k/{token}/responses for one dataset row (answers keyed by machine name = qid)."""
    answers = []
    for s in form["sections"]:
        for q in s["questions"]:
            v = row.get(q["qid"])
            if v is None:
                continue
            a = {"questionId": q["id"]}
            t = q["type"]
            if t == "SINGLE_CHOICE":
                a["optionId"] = next(o["id"] for o in q["options"] if o["text"] == v)
            elif t == "MULTIPLE_CHOICE":
                a["optionIds"] = [o["id"] for o in q["options"] if o["text"] in v]
            elif t in ("RATING", "NPS", "YES_NO"):
                a["value"] = str(v)
            else:
                a["text"] = v
            answers.append(a)
    return {"answers": answers}


def expected_answer_rows(rows):
    """Warehouse `answers` rows: one per single value, one per picked option of a multiple choice."""
    return sum(5 + len(r["topics"]) for r in rows)  # session, rating, nps, liked, improve + one per picked topic (every row has one)


# ------------------------------------------------------------------ state

class State:
    def __init__(self, path):
        self.path = path
        self.d = {}
        if os.path.exists(path):
            with open(path) as f:
                self.d = json.load(f)

    def get(self, k, default=None):
        return self.d.get(k, default)

    def set(self, k, v):
        self.d[k] = v
        os.makedirs(os.path.dirname(self.path), exist_ok=True)
        fd = os.open(self.path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)  # holds a throwaway LabelHive token
        with os.fdopen(fd, "w") as f:
            json.dump(self.d, f, indent=2)


# ------------------------------------------------------------------ steps 1-4: survey side

def step_survey(sv, st, doc):
    sid = st.get("survey_id")
    if sid:
        try:
            sv.get("/api/surveys/%s" % sid)
        except ApiError as e:
            if e.status != 404:
                raise
            sid = None
    if not sid:
        _, _, s = sv.post("/api/surveys", {"title": doc["title"]})
        sid = s["id"]
        jcall("PUT", "%s/api/surveys/%s/draft" % (sv.base, sid), body=doc, headers=sv.h)
        sv.post("/api/surveys/%s/publish" % sid)
        st.set("survey_id", sid)
    print("OK survey=%s title=%r" % (sid, doc["title"]))
    return sid


def step_campaign(sv, st, sid, checks, n_people):
    with open(os.path.join(HERE, "recipients.csv"), encoding="utf-8") as f:
        csv_text = f.read()
    cid = st.get("campaign_id")
    if cid:
        try:
            sv.get("/api/campaigns/%s" % cid)
        except ApiError as e:
            if e.status != 404:
                raise
            cid = None
    if not cid:
        name = "Conference attendees (example)"
        try:
            _, _, imp = jcall("POST", sv.base + "/api/recipient-lists/import?name=" + urllib.parse.quote(name),
                              body=csv_text, headers=dict(sv.h, **{"Content-Type": "text/csv"}))
            list_id, imported = imp["list"]["id"], imp["imported"]
        except ApiError as e:
            if e.status != 409:
                raise
            # a list of that name is left from an earlier run (the state file was deleted): use it
            _, _, lists = sv.get("/api/recipient-lists")
            mine = next(l for l in lists if l["name"] == name)
            list_id, imported = mine["id"], mine["size"]
            print("OK recipient_list=%s (reused)" % list_id)
        checks.eq("recipients_imported", imported, n_people)
        _, _, c = sv.post("/api/campaigns", {"surveyId": sid, "name": "Conference 2026 feedback", "carryAttributes": True})
        cid = c["id"]
        st.set("campaign_id", cid)
        _, _, sync = sv.post("/api/campaigns/%s/recipients/sync" % cid, {"listIds": [list_id]})
        checks.eq("campaign_recipients", sync["total"], n_people)
    else:
        print("OK campaign=%s (reused)" % cid)
    _, _, track = sv.get("/api/campaigns/%s/tracking" % cid)
    checks.eq("campaign_people", track["total"], n_people)
    return cid


def step_links(sv, cid, people, checks):
    """Fresh personal links for everyone who has not answered yet (people who did are not given one again)."""
    _, _, track = sv.get("/api/campaigns/%s/tracking" % cid)
    _, _, text = call("POST", "%s/api/campaigns/%s/links" % (sv.base, cid), headers=sv.h)
    by_email = {p["email"]: i for i, p in enumerate(people)}
    links = {}
    for r in csv.DictReader(io.StringIO(text)):
        links[by_email[r["email"]]] = r["link"].rstrip("/").rsplit("/", 1)[-1]
    checks.eq("personal_links", len(links) + track["responded"], len(people))
    return links


def step_submit(sv, cid, links, rows, checks):
    """Answers go through the personal links with no Authorization header: a respondent has no account."""
    created = existing = 0
    for i, row in enumerate(rows):
        tok = links.get(i)
        if tok is None:        # answered in an earlier run
            existing += 1
            continue
        _, _, form = jcall("GET", "%s/r/k/%s/form" % (sv.base, tok))
        if form["resume"]["submitted"]:
            existing += 1
            continue
        try:
            status, _, _ = call("POST", "%s/r/k/%s/responses" % (sv.base, tok), body=submission_body(form, row),
                                headers={"X-Respondent": "1"}, ok=(201,))
            created += 1
        except ApiError as e:
            if e.status != 409:
                raise
            existing += 1
    print("OK submitted_new=%d already_there=%d" % (created, existing))
    checks.eq("submissions", created + existing, len(rows))
    _, _, track = sv.get("/api/campaigns/%s/tracking" % cid)
    checks.eq("campaign_responded", track["responded"], len(rows))


def step_export(sv, cid, rows, people, doc, checks):
    """Wide export -> submission id per dataset row; labelhive export -> the units to label."""
    session_codes = option_codes(doc, "session")
    want = {}
    for i, r in enumerate(rows):
        want[(people[i]["segment"], session_codes[r["session"]], str(r["rating"]), str(r["nps"]), r["liked"], r["improve"])] = i
    sub_of_row, n = {}, 0
    for text in sv.pages("/api/campaigns/%s/export?format=csv" % cid):
        for rec in csv.DictReader(io.StringIO(text)):
            n += 1
            k = (rec["attr_segment"], rec["session"], rec["rating"], rec["nps"], rec["liked"], rec["improve"])
            if k in want:
                sub_of_row[want[k]] = rec["submission_id"]
    checks.eq("export_wide_rows", n, len(rows))
    checks.eq("export_rows_matched_to_dataset", len(sub_of_row), len(rows))
    tasks = []
    for text in sv.pages("/api/campaigns/%s/export?format=labelhive" % cid):
        tasks += [json.loads(line) for line in text.splitlines() if line.strip()]
    checks.eq("export_labelhive_lines", len(tasks), 2 * len(rows))
    return sub_of_row, tasks


def step_warehouse(rows, cid, checks, timeout=240):
    """Waits for the sink (it polls every WAREHOUSE_POLL_MILLIS) to have loaded every response and answer."""
    want_resp, want_ans = len(rows), expected_answer_rows(rows)
    deadline, last = time.time() + timeout, None
    while True:
        try:
            r = trino.scalar("SELECT count(*) FROM iceberg.surveys.responses WHERE campaign_id = %d" % cid)
            a = trino.scalar("SELECT count(*) FROM iceberg.surveys.answers WHERE campaign_id = %d" % cid)
            last = (r, a)
            if r >= want_resp and a >= want_ans:
                break
        except trino.TrinoError as e:       # the tables appear when the sink first runs
            last = str(e)
        if time.time() > deadline:
            raise SystemExit("the warehouse did not catch up in %ds (last: %s). Is the sink on (EVENTS_ENABLED, WAREHOUSE_TRINO_URL)?" % (timeout, last))
        time.sleep(2)
    checks.eq("warehouse_responses", r, want_resp)
    checks.eq("warehouse_answers", a, want_ans)


# ------------------------------------------------------------------ steps 5-7: LabelHive

def job_specs(suffix):
    sfx = " [%s]" % suffix if suffix else ""
    common = {"goldCadence": 9, "tasksPerPage": 10, "minJudgments": JUDGMENTS, "maxJudgments": JUDGMENTS, "trustFloor": 0.5,
              "autoPromoteToGold": False}
    return {
        "sentiment": dict(common, name="Event feedback: sentiment" + sfx, templateType="MULTIPLE_CHOICE",
                          description="What is the sentiment of this answer from a conference feedback survey? off_topic: not about the conference at all.",
                          templateConfig={"choices": SENTIMENTS, "allowMultiple": False}),
        "topic": dict(common, name="Event feedback: topics" + sfx, templateType="MULTIPLE_CHOICE",
                      description="Which conference topics does this answer talk about? Pick none when it names no topic.",
                      templateConfig={"choices": TOPIC_CHOICES, "allowMultiple": True}),
    }


def answer_for(kind, sentiment, topics):
    return {"choice": sentiment} if kind == "sentiment" else {"choices": sorted(topics)}


def gold_labels(gold_rows, sub_of_row):
    """externalId -> (sentiment, topics) of the 40 hand-checked answers."""
    out = {}
    for g in gold_rows:
        ext = "%s:%s" % (sub_of_row[int(g["row"])], g["field"])
        out[ext] = (g["sentiment"], tuple(g["topics"].split("|")))
    return out


def step_jobs(lh, st, suffix, tasks, gold, checks):
    key = "jobs" + (":" + suffix if suffix else "")
    jobs = st.get(key, {})
    units = []
    for t in tasks:
        d = t["data"]
        units.append({"externalId": "%s:%s" % (d["submission_id"], d["field"]),
                      "payload": {"text": d["text"], "field": d["field"], "submission_id": d["submission_id"],
                                  "segment": (d.get("attributes") or {}).get("segment")}})
    for kind, spec in job_specs(suffix).items():
        jid = jobs.get(kind)
        if jid:
            try:
                jcall("GET", "%s/api/jobs/%s" % (lh.base, jid), headers=lh.svc())
            except ApiError as e:
                if e.status not in (401, 403, 404):
                    raise
                jid = None
        if not jid:
            _, _, job = jcall("POST", lh.base + "/api/jobs", body=spec, headers=lh.svc())
            jid = job["id"]
            jobs[kind] = jid
            st.set(key, jobs)
        body = {"units": []}
        for u in units:
            u = dict(u)
            g = gold.get(u["externalId"])
            if g:
                u["goldAnswer"] = answer_for(kind, g[0], g[1])
            body["units"].append(u)
        _, _, res = jcall("POST", "%s/api/jobs/%s/units/bulk" % (lh.base, jid), body=body, headers=lh.svc())
        if res["errors"]:
            raise SystemExit("LabelHive refused %d units: %s" % (len(res["errors"]), res["errors"][:3]))
        print("OK job_%s=%s created=%s unchanged=%s locked=%s" % (kind, jid, res["created"], res["unchanged"], res["locked"]))
        _, _, info = jcall("GET", "%s/api/jobs/%s" % (lh.base, jid), headers=lh.svc())
        checks.eq("labelhive_%s_units" % kind, info["totalUnits"], len(units))
        checks.eq("labelhive_%s_gold_units" % kind, info["goldUnits"], len(gold))
    return jobs


def noisy(kind, truth, seed_parts):
    """A labeller's answer: the truth with probability LABELLER_ACCURACY, else a seeded wrong label."""
    h = hashlib.sha256((":".join(map(str, seed_parts))).encode()).hexdigest()
    rnd = random.Random(int(h, 16))
    sentiment, topics = truth
    if rnd.random() < LABELLER_ACCURACY:
        return answer_for(kind, sentiment, topics)
    if kind == "sentiment":
        return {"choice": rnd.choice([s for s in SENTIMENTS if s != sentiment])}
    wrong = rnd.choice([c for c in TOPIC_CHOICES if (c,) != tuple(topics) and set([c]) != set(topics)])
    return {"choices": [wrong]}


def judge(lh, jid, worker, unit_id, answer):
    try:
        jcall("POST", "%s/api/jobs/%s/tasks/%s/judgment" % (lh.base, jid, unit_id), body={"answer": answer, "timeMs": 1500},
              headers=lh.as_user(worker))
        return True
    except ApiError as e:
        if e.status == 409:         # "already judged": this labeller has answered that unit
            return False
        raise


def step_labellers(lh, jobs, mode, truth, gold, rows_text_truth, checks):
    """Three labellers (alice, bob, carol) work through the LabelHive feed as people in the UI would."""
    if mode == "none":
        print("OK labellers=none (label the jobs in LabelHive, then run this script again to pull the labels)")
        return
    for kind, jid in jobs.items():
        if mode == "gold":
            _, _, units = jcall("GET", "%s/api/jobs/%s/units" % (lh.base, jid), headers=lh.svc())
            for u in units:
                if u.get("goldAnswer") is None:
                    continue
                g = gold[u["externalId"]]
                for w in WORKERS:
                    judge(lh, jid, w, u["id"], answer_for(kind, g[0], g[1]))
            print("OK labellers=gold job_%s replayed %d gold units x %d" % (kind, len(gold), len(WORKERS)))
            continue
        n = 0
        for w in WORKERS:
            for _ in range(2000):
                _, _, page = jcall("GET", "%s/api/jobs/%s/tasks/next?n=10" % (lh.base, jid), headers=lh.as_user(w))
                tasks = page.get("tasks") or []
                if not tasks:
                    break
                for t in tasks:
                    text = t["payload"]["text"]
                    ext = "%s:%s" % (t["payload"]["submission_id"], t["payload"]["field"])
                    if judge(lh, jid, w, t["id"], noisy(kind, rows_text_truth[text], (kind, w, ext))):
                        n += 1
        # The feed stops when a worker has no gold left to judge, so a tail of units can be short of judgments; top them up
        # directly (the same judgment endpoint the feed's tasks use).
        _, _, units = jcall("GET", "%s/api/jobs/%s/units" % (lh.base, jid), headers=lh.svc())
        topped = 0
        for u in units:
            if u.get("goldAnswer") is not None:
                continue
            have = u["judgmentCount"]
            for w in WORKERS:
                if have >= JUDGMENTS:
                    break
                text = u["payload"]["text"]
                if judge(lh, jid, w, u["id"], noisy(kind, rows_text_truth[text], (kind, w, u["externalId"]))):
                    have += 1; topped += 1
        print("OK labellers=simulate job_%s judgments_from_feed=%d topped_up=%d" % (kind, n, topped))


def pull_results(lh, jid):
    items, after, last = [], None, None
    while True:
        q = "?limit=2000" + ("&after=%s" % after if after else "")
        _, _, res = jcall("GET", "%s/api/jobs/%s/results%s" % (lh.base, jid, q), headers=lh.svc())
        items += res["items"]
        last = res
        after = res.get("nextCursor")
        if not after:
            return items, last


def step_results(lh, jobs, n_units, n_gold, checks, strict_complete):
    out, summaries = {}, {}
    for kind, jid in jobs.items():
        items, res = pull_results(lh, jid)
        checks.eq("labelhive_%s_results" % kind, len(items), n_units)
        p, s = res["progress"], res["summary"]
        summaries[kind] = res
        if strict_complete:
            checks.eq("labelhive_%s_completed_units" % kind, p["completedNonGoldUnits"], n_units - n_gold)
            per_unit = {i["externalId"]: i["judgmentCount"] for i in items if not i["gold"]}
            checks.eq("labelhive_%s_judgments_per_unit" % kind, sorted(set(per_unit.values())), [JUDGMENTS])
            checks.eq("labelhive_%s_judgments_total" % kind, p["judgments"] - sum(i["judgmentCount"] for i in items if i["gold"]),
                      JUDGMENTS * (n_units - n_gold))
        print("OK %s mean_agreement=%s gold_accuracy=%s" % (kind, s["meanAgreement"], s["goldAccuracy"]))
        out[kind] = {i["externalId"]: i for i in items}
    return out, summaries


def merge_labels(results, cid):
    """One row per answer: the consensus of the sentiment job and of the topic job."""
    rows = []
    for ext, s in sorted(results["sentiment"].items()):
        t = results["topic"].get(ext)
        sid, field = ext.rsplit(":", 1)
        sent = (s["consensus"] or {}).get("choice")
        topics = sorted(c for c in ((t or {}).get("consensus") or {}).get("choices", []))
        rows.append({"campaign_id": cid, "submission_id": sid, "field": field, "sentiment": sent, "topics": topics,
                     "sentiment_agreement": s["agreement"], "topic_agreement": (t or {}).get("agreement"), "is_gold": bool(s["gold"])})
    return rows


def write_labels(rows, out):
    os.makedirs(out, exist_ok=True)
    with open(os.path.join(out, "labels.csv"), "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(["submission_id", "field", "sentiment", "topics", "sentiment_agreement", "topic_agreement", "is_gold"])
        for r in rows:
            w.writerow([r["submission_id"], r["field"], r["sentiment"], "|".join(r["topics"]), r["sentiment_agreement"], r["topic_agreement"], r["is_gold"]])


def score(rows, truth_of_ext):
    """Accuracy of the consensus labels against the dataset's hidden truth, on the non-gold answers."""
    s_ok = t_ok = n = 0
    for r in rows:
        if r["is_gold"]:
            continue
        sent, topics = truth_of_ext["%s:%s" % (r["submission_id"], r["field"])]
        n += 1
        s_ok += r["sentiment"] == sent
        t_ok += sorted(r["topics"] or ["none"]) == sorted(topics)
    return s_ok / n, t_ok / n, n


def load_labels_into_trino(rows, cid):
    cells = trino.cells()
    trino.run("DROP TABLE IF EXISTS iceberg.surveys.labels")
    trino.run(cells[0][1])
    values = ",\n".join("(%s)" % ", ".join(trino.sql_literal(r[k]) for k in
                        ("campaign_id", "submission_id", "field", "sentiment", "topics", "sentiment_agreement", "topic_agreement", "is_gold"))
                        for r in rows)
    trino.run("INSERT INTO iceberg.surveys.labels VALUES\n" + values)
    return trino.scalar("SELECT count(*) FROM iceberg.surveys.labels WHERE campaign_id = %d" % cid)


def step_queries(cid, checks, n_people, n_answers):
    cs = trino.cells()
    for i, (title, sql) in enumerate(cs):
        if title.startswith("setup"):
            continue
        cols, res = trino.run(sql.replace("${campaign_id}", str(cid)))
        print("\n-- %s\n%s" % (title, trino.table(cols, res)))
        idx = {c: j for j, c in enumerate(cols)}
        if title.startswith("NPS by segment"):
            checks.eq("nps_by_segment_total", sum(int(r[idx["responses"]]) for r in res), n_people)
        elif title.startswith("Sentiment by session"):
            checks.eq("sentiment_by_session_total", sum(int(r[idx["answers"]]) for r in res), n_answers)
    print()


# ------------------------------------------------------------------ main

def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--labellers", choices=["simulate", "gold", "none"], default="simulate")
    ap.add_argument("--jobs-name", default="", help="suffix for a second pair of LabelHive jobs (e.g. gold)")
    ap.add_argument("--out", default=os.environ.get("EXAMPLE_OUT", os.path.join(HERE, "out")))
    ap.add_argument("--assert", dest="strict", action="store_true", help="exit 1 when a count is not what the example expects")
    ap.add_argument("--no-warehouse", action="store_true", help="skip the Trino steps (no warehouse stack)")
    a = ap.parse_args(argv)

    token = os.environ.get("SURVEY_TOKEN")
    if not token:
        print("set SURVEY_TOKEN to an API token of the survey service (its API_TOKENS)", file=sys.stderr)
        return 2
    sv = Survey(os.environ.get("SURVEY_URL", "http://localhost:18007"), token)
    lh = LabelHive(os.environ.get("LABELHIVE_URL", "http://localhost:18010"), os.environ.get("LABELHIVE_TOKEN"),
                   os.environ.get("LABELHIVE_ADMIN", "demo"))
    st = State(os.path.join(a.out, "state.json"))
    checks = Checks(a.strict)

    with open(os.path.join(HERE, "survey.json"), encoding="utf-8") as f:
        doc = json.load(f)
    people, rows = read_csv("recipients.csv"), read_responses()
    gold_rows = read_csv("gold.csv")
    text_truth = truth_by_text(rows)
    print("dataset: %d recipients, %d responses, %d gold labels\n" % (len(people), len(rows), len(gold_rows)))

    try:
        sid = step_survey(sv, st, doc)
        cid = step_campaign(sv, st, sid, checks, len(people))
        links = step_links(sv, cid, people, checks)
        step_submit(sv, cid, links, rows, checks)
        sub_of_row, tasks = step_export(sv, cid, rows, people, doc, checks)
        if not a.no_warehouse:
            step_warehouse(rows, cid, checks)

        if not lh.token:
            lh.token = st.get("labelhive_token")
            if lh.token:
                try:
                    jcall("GET", lh.base + "/api/jobs/0", headers=lh.svc(), ok=(200, 403, 404))
                except ApiError as e:
                    if e.status == 401:      # revoked or from another LabelHive: mint a new one
                        lh.token = None
        if not lh.token:
            lh.mint_token()
            st.set("labelhive_token", lh.token)
        gold = gold_labels(gold_rows, sub_of_row)
        checks.eq("gold_units", len(gold), len(gold_rows))
        jobs = step_jobs(lh, st, a.jobs_name, tasks, gold, checks)

        truth_of_ext = {"%s:%s" % (sub_of_row[i], f): text_truth[r[f]] for i, r in enumerate(rows) for f in FIELDS}
        step_labellers(lh, jobs, a.labellers, truth_of_ext, gold, text_truth, checks)

        complete = a.labellers != "none"
        if a.labellers == "gold":
            results, summaries = step_results(lh, jobs, len(tasks), len(gold), checks, strict_complete=False)
            for kind in jobs:
                checks.eq("labelhive_%s_gold_accuracy" % kind, summaries[kind]["summary"]["goldAccuracy"], 1.0)
        else:
            results, summaries = step_results(lh, jobs, len(tasks), len(gold), checks, strict_complete=complete)
            labels = merge_labels(results, cid)
            if complete and not a.jobs_name:
                s_acc, t_acc, n = score(labels, truth_of_ext)
                print("OK label_accuracy_vs_truth sentiment=%.3f topics=%.3f (on %d non-gold answers)" % (s_acc, t_acc, n))
                checks.at_least("sentiment_accuracy", round(s_acc, 3), 0.80)
                checks.at_least("topic_accuracy", round(t_acc, 3), 0.80)
                write_labels(labels, a.out)
                print("OK wrote %s" % os.path.join(a.out, "labels.csv"))
                if not a.no_warehouse:
                    checks.eq("warehouse_labels", load_labels_into_trino(labels, cid), len(tasks))
                    step_queries(cid, checks, len(people), len(tasks))
    except ApiError as e:
        print("FAIL %s" % e, file=sys.stderr)
        return 1
    except trino.TrinoError as e:
        print("FAIL warehouse: %s" % e, file=sys.stderr)
        return 1

    if checks.failed:
        print("\n%d check(s) failed: %s" % (len(checks.failed), ", ".join(checks.failed)))
        return 1 if checks.strict else 0
    print("\nDone: every count matches.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
