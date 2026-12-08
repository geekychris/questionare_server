"""Exercises load.py against stand-ins for LabelHive and Trino (and a real survey service when SURVEY_URL and SURVEY_TOKEN are set).

    python3 -m unittest test_load                                          # the pieces that need no service
    SURVEY_URL=http://localhost:8080 SURVEY_TOKEN=... python3 -m unittest test_load   # the whole loader, fake LabelHive + Trino

The stand-ins follow LabelHive's documented behaviour (SERVICE tokens only reach their own jobs; the worker feed is gold-gated;
judgments are final per worker). The real thing is exercised by the CI job "example" on the docker compose stack.
"""
import json
import os
import random
import re
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import load  # noqa: E402


class FakeLabelHive:
    def __init__(self):
        self.jobs, self.units, self.judgments, self.next_id = {}, {}, {}, 1
        self.token = "lh_fake"

    def handler(outer):
        class H(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def send(self, status, doc=None):
                body = json.dumps(doc).encode() if doc is not None else b""
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def body(self):
                n = int(self.headers.get("Content-Length") or 0)
                return json.loads(self.rfile.read(n)) if n else None

            def route(self, method):
                path = self.path.split("?")[0]
                user = self.headers.get("X-User-Id")
                bearer = self.headers.get("Authorization")
                if path == "/api/tokens" and method == "POST":
                    return self.send(200, {"token": outer.token}) if user == "demo" else self.send(401)
                m = re.match(r"^/api/jobs/(\d+)/tasks/next$", path)
                if m and method == "GET":
                    return self.feed(int(m.group(1)), user)
                m = re.match(r"^/api/jobs/(\d+)/tasks/(\d+)/judgment$", path)
                if m and method == "POST":
                    return self.judgment(int(m.group(1)), int(m.group(2)), user, self.body())
                if bearer != "Bearer " + outer.token:
                    return self.send(401)
                if path == "/api/jobs" and method == "POST":
                    job = self.body()
                    job["id"] = outer.next_id
                    outer.next_id += 1
                    outer.jobs[job["id"]] = job
                    outer.units[job["id"]] = {}
                    return self.send(200, job)
                m = re.match(r"^/api/jobs/(\d+)(/.*)?$", path)
                if not m or int(m.group(1)) not in outer.jobs:
                    return self.send(403)
                jid, rest = int(m.group(1)), m.group(2) or ""
                units = outer.units[jid]
                if rest == "" and method == "GET":
                    return self.send(200, {"job": outer.jobs[jid], "totalUnits": len(units), "goldUnits": sum(1 for u in units.values() if u["goldAnswer"])})
                if rest == "/units/bulk":
                    created = unchanged = 0
                    for item in self.body()["units"]:
                        if item["externalId"] in units:
                            unchanged += 1
                            continue
                        units[item["externalId"]] = {"id": outer.next_id, "externalId": item["externalId"], "payload": item["payload"],
                                                     "goldAnswer": item.get("goldAnswer"), "judgmentCount": 0, "jobId": jid}
                        outer.next_id += 1
                        created += 1
                    return self.send(200, {"jobId": jid, "created": created, "updated": 0, "unchanged": unchanged, "locked": 0, "errors": []})
                if rest == "/units":
                    return self.send(200, [dict(u, judgmentCount=len(outer.judgments.get(u["id"], {}))) for u in units.values()])
                if rest == "/results":
                    return self.send(200, outer.results(jid))
                return self.send(403)

            def feed(self, jid, user):
                units = outer.units[jid].values()
                mine = lambda u: user in outer.judgments.get(u["id"], {})
                gold = [u for u in units if u["goldAnswer"] and not mine(u)]
                if not gold:                      # LabelHive's gold gate
                    return self.send(200, {"tasks": [], "code": "COME_BACK_LATER", "message": "caught up"})
                need = [u for u in units if not u["goldAnswer"] and not mine(u) and len(outer.judgments.get(u["id"], {})) < 3]
                rnd = random.Random(1)
                page = gold[:1] + rnd.sample(need, min(9, len(need)))
                page += gold[1:10 - len(page) + 1] if len(page) < 10 else []
                return self.send(200, {"tasks": [{"id": u["id"], "payload": u["payload"]} for u in page]})

            def judgment(self, jid, uid, user, body):
                j = outer.judgments.setdefault(uid, {})
                if user in j:
                    return self.send(409, {"error": "already judged"})
                j[user] = body["answer"]
                return self.send(200, {"ok": True})

            def do_GET(self):
                self.route("GET")

            def do_POST(self):
                self.route("POST")
        return H

    def results(self, jid):
        """Consensus, agreement and gold outcome per unit, like LabelHive's /results (pairwise agreement, strict-majority multi-select)."""
        multi = self.jobs[jid]["templateConfig"]["allowMultiple"]
        key = (lambda a: tuple(sorted(a["choices"]))) if multi else (lambda a: a["choice"])
        items, gold_attempts, gold_right, agree, done = [], 0, 0, [], 0
        for u in sorted(self.units[jid].values(), key=lambda u: u["id"]):
            js = list(self.judgments.get(u["id"], {}).values())
            gold = u["goldAnswer"] is not None
            consensus = None
            if js:
                if multi:
                    counts = {}
                    for a in js:
                        for c in a["choices"]:
                            counts[c] = counts.get(c, 0) + 1
                    consensus = {"choices": sorted(c for c, n in counts.items() if n * 2 > len(js))}
                else:
                    counts = {}
                    for a in js:
                        counts[a["choice"]] = counts.get(a["choice"], 0) + 1
                    consensus = {"choice": max(sorted(counts), key=counts.get)}
            ag = None
            if len(js) >= 2:
                pairs = [(x, y) for i, x in enumerate(js) for y in js[i + 1:]]
                ag = round(sum(1.0 if key(x) == key(y) else 0.0 for x, y in pairs) / len(pairs), 3)
            if gold:
                for a in js:
                    gold_attempts += 1
                    gold_right += key(a) == key(u["goldAnswer"])
            elif len(js) >= 3:
                done += 1
            if ag is not None and not gold:
                agree.append(ag)
            items.append({"unitId": u["id"], "externalId": u["externalId"], "status": "COMPLETED" if (not gold and len(js) >= 3) else "OPEN",
                          "judgmentCount": len(js), "consensus": consensus, "agreement": ag, "gold": gold,
                          "goldCorrect": (key(consensus) == key(u["goldAnswer"])) if gold and consensus else None})
        units = self.units[jid].values()
        n_gold = sum(1 for u in units if u["goldAnswer"] is not None)
        return {"jobId": jid, "items": items, "nextCursor": None,
                "progress": {"totalUnits": len(items), "completedUnits": done, "goldUnits": n_gold, "nonGoldUnits": len(items) - n_gold,
                             "completedNonGoldUnits": done, "judgments": sum(i["judgmentCount"] for i in items)},
                "summary": {"meanAgreement": round(sum(agree) / len(agree), 3) if agree else None, "goldAttempts": gold_attempts,
                            "goldAccuracy": round(gold_right / gold_attempts, 3) if gold_attempts else None}}

    def start(self):
        self.srv = ThreadingHTTPServer(("127.0.0.1", 0), self.handler())
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()
        return "http://127.0.0.1:%d" % self.srv.server_address[1]


class FakeTrino:
    """Answers the loader's statements with the counts the example expects; it does not run SQL."""

    def __init__(self, responses, answers, labels):
        self.counts = {"responses": responses, "answers": answers, "labels": labels}
        self.statements = []

    def start(self):
        outer = self

        class H(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_POST(self):
                sql = self.rfile.read(int(self.headers["Content-Length"])).decode()
                outer.statements.append(sql)
                m = re.search(r"count\(\*\) FROM iceberg\.surveys\.(\w+)", sql)
                if m:
                    doc = {"columns": [{"name": "c"}], "data": [[outer.counts[m.group(1)]]]}
                elif "GROUP BY" in sql:
                    cols = ["segment", "responses", "answers"]
                    doc = {"columns": [{"name": c} for c in cols], "data": [["a", 100, 200], ["b", 100, 200]]}
                else:
                    doc = {"columns": [], "data": []}
                body = json.dumps(doc).encode()
                self.send_response(200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
        self.srv = ThreadingHTTPServer(("127.0.0.1", 0), H)
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()
        return "http://127.0.0.1:%d" % self.srv.server_address[1]


@unittest.skipUnless(os.environ.get("SURVEY_URL") and os.environ.get("SURVEY_TOKEN"), "needs a running survey service (SURVEY_URL, SURVEY_TOKEN)")
class WholeLoader(unittest.TestCase):
    def run_loader(self, out, *args):
        lh, tr = self.lh, self.tr
        os.environ.update(LABELHIVE_URL=self.lh_url, TRINO_URL=self.tr_url)
        os.environ.pop("LABELHIVE_TOKEN", None)
        return load.main(["--out", out, "--assert"] + list(args))

    def test_runs_end_to_end_and_again_without_changes(self):
        rows = load.read_responses()
        self.lh = FakeLabelHive()
        self.lh_url = self.lh.start()
        self.tr = FakeTrino(200, load.expected_answer_rows(rows), 400)
        self.tr_url = self.tr.start()
        with tempfile.TemporaryDirectory() as out:
            self.assertEqual(0, self.run_loader(out))
            self.assertEqual(2, len(self.lh.jobs))
            self.assertTrue(all(len(u) == 400 for u in self.lh.units.values()))
            self.assertTrue(os.path.exists(os.path.join(out, "labels.csv")))
            with open(os.path.join(out, "labels.csv")) as f:
                self.assertEqual(401, len(f.readlines()))
            self.assertEqual(0, self.run_loader(out))           # a rerun changes nothing
            self.assertEqual(2, len(self.lh.jobs))
            self.assertEqual(0, self.run_loader(out, "--jobs-name", "gold", "--labellers", "gold"))
            self.assertEqual(4, len(self.lh.jobs))


class Helpers(unittest.TestCase):
    def test_submission_body_maps_every_type(self):
        with open(os.path.join(HERE, "survey.json")) as f:
            doc = json.load(f)
        form = {"sections": [{"questions": [
            {"id": 11, "qid": "session", "type": "SINGLE_CHOICE", "options": [{"id": 1, "text": "Closing keynote"}, {"id": 2, "text": "Tooling showcase"}]},
            {"id": 12, "qid": "rating", "type": "RATING"}, {"id": 13, "qid": "nps", "type": "NPS"},
            {"id": 14, "qid": "liked", "type": "LONG_TEXT"},
            {"id": 15, "qid": "topics", "type": "MULTIPLE_CHOICE", "options": [{"id": 7, "text": "Food"}, {"id": 8, "text": "Venue"}, {"id": 9, "text": "Speakers"}]}]}]}
        body = load.submission_body(form, {"session": "Tooling showcase", "rating": 4, "nps": 9, "liked": "Nice", "topics": ["Food", "Speakers"], "_truth": {}})
        self.assertEqual({"answers": [{"questionId": 11, "optionId": 2}, {"questionId": 12, "value": "4"}, {"questionId": 13, "value": "9"},
                                      {"questionId": 14, "text": "Nice"}, {"questionId": 15, "optionIds": [7, 9]}]}, body)
        self.assertIn("session", [q["qid"] for s in doc["sections"] for q in s["questions"]])

    def test_truth_is_a_function_of_the_text(self):
        t = load.truth_by_text(load.read_responses())
        self.assertGreater(len(t), 50)

    def test_expected_answer_rows(self):
        rows = load.read_responses()
        self.assertEqual(200 * 5 + sum(len(r["topics"]) for r in rows), load.expected_answer_rows(rows))

    def test_noisy_labeller_is_deterministic_and_about_85_percent_right(self):
        truth = ("negative", ("venue",))
        a = [load.noisy("sentiment", truth, ("sentiment", "alice", "u%d" % i)) for i in range(2000)]
        self.assertEqual(a, [load.noisy("sentiment", truth, ("sentiment", "alice", "u%d" % i)) for i in range(2000)])
        right = sum(1 for x in a if x == {"choice": "negative"}) / 2000
        self.assertTrue(0.82 < right < 0.88, right)
        for i in range(300):
            t = load.noisy("topic", ("positive", ("none",)), ("topic", "bob", i))
            self.assertTrue(set(t["choices"]) <= set(load.TOPIC_CHOICES))


if __name__ == "__main__":
    unittest.main()
