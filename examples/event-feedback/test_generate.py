"""Docker-free checks of the example dataset: python3 -I -m unittest examples/event-feedback/test_generate.py"""
import csv
import json
import os
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import generate  # noqa: E402


class Determinism(unittest.TestCase):
    def test_checked_in_files_match_the_seed(self):
        self.assertEqual(0, generate.main(["--check"]))

    def test_check_command_line_exits_zero(self):
        r = subprocess.run([sys.executable, "-I", os.path.join(HERE, "generate.py"), "--check"], capture_output=True, text=True)
        self.assertEqual(0, r.returncode, r.stderr)

    def test_a_different_seed_does_not_match(self):
        self.assertEqual(1, generate.main(["--check", "--seed", "1"]))

    def test_same_seed_twice_is_identical(self):
        self.assertEqual(generate.build(generate.Rng(7)), generate.build(generate.Rng(7)))

    def test_check_detects_a_changed_file(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(0, generate.main(["--out", d]))
            self.assertEqual(0, generate.main(["--check", "--out", d]))
            with open(os.path.join(d, "gold.csv"), "a") as f:
                f.write("x\n")
            self.assertEqual(1, generate.main(["--check", "--out", d]))


class Shape(unittest.TestCase):
    def rows(self):
        with open(os.path.join(HERE, "responses.jsonl"), encoding="utf-8") as f:
            return [json.loads(line) for line in f if line.strip()]

    def test_counts_and_classes(self):
        rows = self.rows()
        self.assertEqual(200, len(rows))
        with open(os.path.join(HERE, "recipients.csv"), encoding="utf-8", newline="") as f:
            people = list(csv.DictReader(f))
        self.assertEqual(200, len(people))
        self.assertTrue(all(p["email"].endswith("@example.com") for p in people))
        self.assertEqual(200, len({p["email"] for p in people}))
        self.assertEqual(set(generate.SENTIMENTS), {r["_truth"][f]["sentiment"] for r in rows for f in ("liked", "improve")})
        self.assertEqual(set(generate.TOPIC_ORDER), {t for r in rows for f in ("liked", "improve") for t in r["_truth"][f]["topics"]})
        self.assertTrue(all(r["topics"] for r in rows))

    def test_a_person_can_be_matched_to_their_row_by_what_they_wrote(self):
        # load.py pairs submissions with rows by (segment, session, rating, nps, liked, improve); that key must be unique
        with open(os.path.join(HERE, "recipients.csv"), encoding="utf-8", newline="") as f:
            people = list(csv.DictReader(f))
        keys = {(people[r["row"]]["segment"], r["session"], r["rating"], r["nps"], r["liked"], r["improve"]) for r in self.rows()}
        self.assertEqual(200, len(keys))

    def test_gold_is_stratified_and_unique(self):
        with open(os.path.join(HERE, "gold.csv"), encoding="utf-8", newline="") as f:
            gold = list(csv.DictReader(f))
        self.assertEqual(40, len(gold))
        for s in generate.SENTIMENTS:
            self.assertEqual(10, sum(1 for g in gold if g["sentiment"] == s))
        self.assertEqual(40, len({g["text"] for g in gold}))
        self.assertEqual(40, len({(g["row"], g["field"]) for g in gold}))
        seen = {t for g in gold for t in g["topics"].split("|")}
        self.assertTrue(set(generate.TOPIC_ORDER) <= seen)


if __name__ == "__main__":
    unittest.main()
