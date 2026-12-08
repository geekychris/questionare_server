#!/usr/bin/env python3
"""Generates the synthetic dataset of the event-feedback example (SURVEY-6). Python 3 standard library only.

    python3 generate.py            write recipients.csv, responses.jsonl, responses.csv, gold.csv next to this file
    python3 generate.py --check    regenerate in memory and exit 1 if a checked-in file differs (CI runs this)

Everything is derived from one seed (default 20261206), so the files are reproducible byte for byte.
All people are invented and use example.com addresses; nobody here is real.

Each free-text answer is composed from phrase banks, so its true sentiment and topics are known by construction.
They are kept in responses.jsonl under "_truth" (the loader never sends them to the survey service) and are
what the simulated labellers start from and what the example scores itself against. gold.csv is a stratified
pick of 40 of the 400 free-text answers; a person reads those 40 and corrects the generator where it is wrong.
"""
import argparse
import csv
import io
import json
import os
import sys

SEED = 20261206
HERE = os.path.dirname(os.path.abspath(__file__))

N_PEOPLE = 200
N_GOLD = 40

SESSIONS = ["Opening keynote", "Hands-on workshop", "Panel: the road ahead", "Lightning talks",
            "Deep dive: performance", "Deep dive: security", "Tooling showcase", "Closing keynote"]
# topic slug -> option text in the survey's "topics" question
TOPICS = {"keynotes": "Keynotes", "workshops": "Workshops", "networking": "Networking", "venue": "Venue",
          "food": "Food", "schedule": "Schedule", "speakers": "Speakers", "tools_demos": "Tooling and demos"}
TOPIC_ORDER = list(TOPICS)
SENTIMENTS = ["positive", "negative", "mixed", "off_topic"]

FIRST = ["Amira", "Ben", "Chiara", "Dmitri", "Elena", "Farid", "Grace", "Hiro", "Ines", "Jonas", "Kofi", "Lena",
         "Mateo", "Nadia", "Omar", "Priya", "Quinn", "Rosa", "Sven", "Tara", "Uma", "Viktor", "Wanjiru", "Xavier",
         "Yara", "Zoltan", "Aiko", "Bruno", "Carmen", "Dev", "Esther", "Felix", "Greta", "Hassan", "Ilse", "Jamal",
         "Katya", "Liam", "Mei", "Noor"]
LAST = ["Abara", "Brandt", "Castillo", "Dubois", "Eriksen", "Fontaine", "Gallagher", "Haddad", "Ivanov", "Jansen",
        "Kowalski", "Lindqvist", "Moreau", "Nakamura", "Okafor", "Petrov", "Quintero", "Rinaldi", "Sato", "Tanaka",
        "Ueda", "Varga", "Walsh", "Xu", "Yilmaz", "Zimmer", "Andersson", "Bianchi", "Chaudhry", "Dlamini", "Evans",
        "Farouk", "Garcia", "Hoang", "Iyer", "Jovanovic", "Keller", "Lopez", "Mbeki", "Novak"]

SEGMENTS = ["attendee", "speaker", "sponsor", "student"]
SEGMENT_WEIGHTS = [0.52, 0.12, 0.14, 0.22]
ROLES = ["engineer", "manager", "designer", "researcher", "other"]
ROLE_WEIGHTS = [0.45, 0.2, 0.1, 0.1, 0.15]
# share of happy / mixed / unhappy people per segment
MOODS = ["happy", "mixed", "unhappy"]
MOOD_WEIGHTS = {"attendee": [0.45, 0.35, 0.20], "speaker": [0.70, 0.20, 0.10],
                "sponsor": [0.25, 0.40, 0.35], "student": [0.50, 0.30, 0.20]}

POS = {
    "keynotes": ["The opening keynote set exactly the right tone", "Loved the closing keynote, it gave me ideas to take home",
                 "The keynote was inspiring and well paced", "Great keynote stories from people who have done the work"],
    "workshops": ["The hands-on workshop was the best part, I built something real", "The workshop exercises were well prepared",
                  "Really practical workshop with helpful mentors", "I learned more in the workshop than in a month at my desk"],
    "networking": ["Great networking, I met three people I will work with", "The networking breaks were relaxed and useful",
                   "I loved the hallway conversations and networking", "Easy to meet people, the networking was friendly"],
    "venue": ["The venue was bright and easy to get around", "Lovely venue with good signage", "The venue had plenty of space and daylight",
              "The venue was comfortable and the rooms were well set up"],
    "food": ["The food was excellent, especially lunch", "Coffee and snacks were always topped up", "Great vegetarian options at lunch",
             "The catering was fresh and plentiful"],
    "schedule": ["The schedule was well balanced with enough breaks", "Sessions started on time, which I appreciated",
                 "Good pacing across the day on the schedule", "The schedule left room to switch between tracks"],
    "speakers": ["The speakers were knowledgeable and engaging", "Brilliant speakers who stayed to answer questions",
                 "Speaker quality was consistently high", "The speakers were clear and well prepared"],
    "tools_demos": ["The live demos made the tools click for me", "The tooling showcase was a highlight",
                    "Great tool demos, I am trying two of them this week", "The demos were clear and showed real workflows"],
}
NEG = {
    "keynotes": ["The keynote was mostly a product pitch", "The keynote ran long and lost me halfway",
                 "The keynote slides were unreadable from the back", "The closing keynote repeated what we heard in the morning"],
    "workshops": ["The workshop was too crowded to get any help", "Workshop setup took half of the time",
                  "The workshop material was out of date", "The workshop moved too fast for beginners"],
    "networking": ["It was hard to meet anyone, the networking felt cliquey", "There was not enough time to network between talks",
                   "The networking mixer was too loud to talk", "No real networking space, everyone stayed in the hall"],
    "venue": ["The venue was freezing and the rooms were too small", "The wifi at the venue kept dropping",
              "The venue was hard to find and the signs were confusing", "The venue was too far from the station and hard to reach"],
    "food": ["The lunch queue was 40 minutes and the food was cold", "There was not enough vegetarian food",
             "The coffee ran out by mid-morning", "The catering was bland and overpriced"],
    "schedule": ["The schedule was packed with no time to breathe", "Sessions overlapped so I missed things I wanted to see",
                 "Talks kept running over and the schedule fell apart", "The schedule had a long gap after lunch and a rush at the end"],
    "speakers": ["Some speakers just read their slides", "A couple of speakers were unprepared",
                 "The speakers rushed through their slides", "A few speakers were hard to hear and hard to follow"],
    "tools_demos": ["The demos kept failing on stage", "The tool demos were too basic", "The tooling showcase felt like an advert",
                    "The demos were too fast to follow"],
}
POS_GENERIC = ["Great event overall, thank you!", "Really enjoyed it and I will come again.", "Well organised and worth the trip.",
               "A thoroughly good day.", "Nothing to improve, it was excellent.", "Keep doing exactly what you are doing."]
NEG_GENERIC = ["Disappointing overall.", "Not worth the ticket price.", "I expected much more from this event.",
               "Poorly organised from start to finish.", "Nothing good to say, sorry."]
MIXED_GENERIC = ["Some good moments but it was uneven overall.", "Parts were great and parts were a letdown.",
                 "Mixed feelings: it was fine in places and frustrating in others."]
OFF_TOPIC = ["Can I get a receipt for my ticket?", "Is there a mailing list for the next one?", "n/a", "No comment.",
             "Looking for a lift to the airport on Friday.", "Please send the slide decks to my manager.",
             "test", "Hello", "Who do I ask about a sponsorship invoice?", "I forgot my umbrella somewhere, has anyone seen it?"]
CONNECT = ["but", "although", "though", "however", "while"]
# "liked": people write about what was good; "improve": about what was not. Weights over [positive, mixed, negative, off_topic]
TEXT_MIX = {
    "liked": {"happy": [0.85, 0.08, 0.00, 0.07], "mixed": [0.60, 0.30, 0.00, 0.10], "unhappy": [0.30, 0.30, 0.15, 0.25]},
    "improve": {"happy": [0.30, 0.20, 0.40, 0.10], "mixed": [0.05, 0.30, 0.50, 0.15], "unhappy": [0.00, 0.10, 0.75, 0.15]},
}
SENT_KEYS = ["positive", "mixed", "negative", "off_topic"]


class Rng:
    """Thin wrapper over random.Random using only random(), so the output does not depend on the Python version."""

    def __init__(self, seed):
        import random
        self.r = random.Random(seed)

    def pick(self, seq):
        return seq[int(self.r.random() * len(seq))]

    def weighted(self, seq, weights):
        x = self.r.random() * sum(weights)
        for item, w in zip(seq, weights):
            x -= w
            if x < 0:
                return item
        return seq[-1]

    def chance(self, p):
        return self.r.random() < p

    def between(self, lo, hi):
        return lo + int(self.r.random() * (hi - lo + 1))

    def shuffle(self, items):
        items = list(items)
        for i in range(len(items) - 1, 0, -1):
            j = int(self.r.random() * (i + 1))
            items[i], items[j] = items[j], items[i]
        return items


def people(rng):
    pairs = [(f, l) for f in FIRST for l in LAST]
    chosen = rng.shuffle(pairs)[:N_PEOPLE]
    out = []
    for f, l in chosen:
        out.append({"name": f + " " + l, "email": (f + "." + l).lower() + "@example.com",
                    "segment": rng.weighted(SEGMENTS, SEGMENT_WEIGHTS), "role": rng.weighted(ROLES, ROLE_WEIGHTS)})
    return out


def order(topics):
    return [t for t in TOPIC_ORDER if t in topics]


def text(rng, sentiment):
    """(text, topics) for one free-text answer of the given true sentiment."""
    if sentiment == "off_topic":
        return rng.pick(OFF_TOPIC), []
    if sentiment == "mixed":
        return (rng.pick(MIXED_GENERIC), []) if rng.chance(0.25) else mixed_text(rng)
    bank, generic = (POS, POS_GENERIC) if sentiment == "positive" else (NEG, NEG_GENERIC)
    if rng.chance(0.4):
        return rng.pick(generic), []
    first = rng.pick(TOPIC_ORDER)
    if rng.chance(0.3):
        second = rng.pick([t for t in TOPIC_ORDER if t != first])
        return "%s. %s." % (rng.pick(bank[first]), rng.pick(bank[second])), order([first, second])
    return rng.pick(bank[first]) + ".", [first]


def mixed_text(rng):
    a = rng.pick(TOPIC_ORDER)
    b = rng.pick([t for t in TOPIC_ORDER if t != a])
    pos, neg = rng.pick(POS[a]), rng.pick(NEG[b])
    neg = neg[0].lower() + neg[1:]
    return "%s, %s %s." % (pos, rng.pick(CONNECT), neg), order([a, b])


def responses(rng, ppl):
    rows = []
    for i, p in enumerate(ppl):
        mood = rng.weighted(MOODS, MOOD_WEIGHTS[p["segment"]])
        if mood == "happy":
            rating, nps = rng.weighted([3, 4, 5], [0.1, 0.35, 0.55]), rng.weighted([7, 8, 9, 10], [0.08, 0.2, 0.37, 0.35])
        elif mood == "mixed":
            rating, nps = rng.weighted([2, 3, 4], [0.15, 0.5, 0.35]), rng.weighted([4, 5, 6, 7, 8, 9], [0.08, 0.14, 0.22, 0.3, 0.2, 0.06])
        else:
            rating, nps = rng.weighted([1, 2, 3], [0.35, 0.45, 0.2]), rng.weighted([0, 1, 2, 3, 4, 5, 6, 7], [0.1, 0.08, 0.14, 0.16, 0.18, 0.16, 0.12, 0.06])
        row = {"row": i, "session": rng.pick(SESSIONS), "rating": rating, "nps": nps}
        truth, mentioned = {}, []
        for field in ("liked", "improve"):
            s = rng.weighted(SENT_KEYS, TEXT_MIX[field][mood])
            t, topics = text(rng, s)
            row[field] = t
            truth[field] = {"sentiment": s, "topics": topics}
            mentioned += topics
        picks = list(dict.fromkeys(mentioned))
        for t in rng.shuffle(TOPIC_ORDER)[:rng.between(0, 2)]:
            if t not in picks:
                picks.append(t)
        if not picks:  # the question is optional, but the example always has one, so the warehouse count is exact
            picks.append(TOPIC_ORDER[i % len(TOPIC_ORDER)])
        row["topics"] = [TOPICS[t] for t in order(picks)]
        row["_truth"] = truth
        rows.append(row)
    return rows


def gold(rng, rows):
    """Stratified pick of N_GOLD (row, field) answers: equal per sentiment class, every topic at least twice."""
    cands = [(r["row"], f, r["_truth"][f]) for r in rows for f in ("liked", "improve")]
    cands = rng.shuffle(cands)
    per = N_GOLD // len(SENTIMENTS)
    need = {s: per for s in SENTIMENTS}
    picked = []

    def fresh(c):
        # a gold set that repeats "test" or "n/a" teaches nothing: every text appears once
        return c not in picked and all(c[2] is not p[2] and rows[c[0]][c[1]] != rows[p[0]][p[1]] for p in picked)

    def take(c):
        picked.append(c)
        need[c[2]["sentiment"]] -= 1

    for topic in TOPIC_ORDER * 2:
        have = sum(1 for c in picked if topic in c[2]["topics"])
        if have >= 2:
            continue
        for c in cands:
            if fresh(c) and topic in c[2]["topics"] and need[c[2]["sentiment"]] > 0:
                take(c)
                break
    for c in cands:
        if fresh(c) and need[c[2]["sentiment"]] > 0:
            take(c)
    out = []
    for r, f, t in sorted(picked, key=lambda c: (c[0], c[1])):
        out.append({"row": r, "field": f, "text": rows[r][f], "sentiment": t["sentiment"], "topics": "|".join(t["topics"]) or "none"})
    return out


def build(rng):
    ppl = people(rng)
    rows = responses(rng, ppl)
    g = gold(rng, rows)
    files = {}
    files["recipients.csv"] = to_csv(["name", "email", "segment", "role"], [[p["name"], p["email"], p["segment"], p["role"]] for p in ppl])
    files["responses.jsonl"] = "".join(json.dumps(r, ensure_ascii=False, separators=(", ", ": ")) + "\n" for r in rows)
    files["responses.csv"] = to_csv(["row", "session", "rating", "nps", "liked", "improve", "topics"],
                                    [[r["row"], r["session"], r["rating"], r["nps"], r["liked"], r["improve"], "|".join(r["topics"])] for r in rows])
    files["gold.csv"] = to_csv(["row", "field", "text", "sentiment", "topics"],
                               [[x["row"], x["field"], x["text"], x["sentiment"], x["topics"]] for x in g])
    return files


def to_csv(header, rows):
    buf = io.StringIO()
    w = csv.writer(buf, lineterminator="\n")
    w.writerow(header)
    w.writerows(rows)
    return buf.getvalue()


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--seed", type=int, default=SEED)
    ap.add_argument("--out", default=HERE)
    ap.add_argument("--check", action="store_true", help="compare with the files in --out instead of writing")
    a = ap.parse_args(argv)
    files = build(Rng(a.seed))
    if a.check:
        bad = []
        for name, want in files.items():
            path = os.path.join(a.out, name)
            have = open(path, encoding="utf-8", newline="").read() if os.path.exists(path) else None
            if have != want:
                bad.append(name)
        if bad:
            print("out of date (run generate.py): " + ", ".join(bad), file=sys.stderr)
            return 1
        print("OK dataset matches seed %d (%s)" % (a.seed, ", ".join(files)))
        return 0
    for name, body in files.items():
        with open(os.path.join(a.out, name), "w", encoding="utf-8", newline="") as f:
            f.write(body)
    print("wrote %s (seed %d)" % (", ".join(files), a.seed))
    return 0


if __name__ == "__main__":
    sys.exit(main())
