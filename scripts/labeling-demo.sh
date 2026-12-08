#!/usr/bin/env bash
# Runs the labeling example against a running server: imports the survey, replays the 60 example
# responses, and writes the LabelHive tasks and the warehouse CSV to ./labeling-out/.
#   API_TOKEN=secret scripts/labeling-demo.sh [http://localhost:8080]
# The server must accept 60 quick submissions from one address: start it with RESPONDENT_BOT_CHECK=false
# RESPONDENT_SUBMITS_PER_HOUR=1000 (demo only). Needs curl, jq and python3. See docs/examples/labeling/README.md.
set -euo pipefail
BASE="${1:-http://localhost:8080}"
DIR="$(cd "$(dirname "$0")/../docs/examples/labeling" && pwd)"
OUT="${OUT:-labeling-out}"
AUTH=(-H "Authorization: Bearer ${API_TOKEN:?set API_TOKEN}" -H "Content-Type: application/json")
mkdir -p "$OUT"

SURVEY=$(curl -fsS "${AUTH[@]}" -X POST "$BASE/api/surveys" -d "$(jq '{title}' "$DIR/survey.json")" | jq -r .id)
curl -fsS "${AUTH[@]}" -X PUT "$BASE/api/surveys/$SURVEY/draft" -d @"$DIR/survey.json" >/dev/null
curl -fsS "${AUTH[@]}" -X POST "$BASE/api/surveys/$SURVEY/publish" >/dev/null
CAMPAIGN=$(curl -fsS "${AUTH[@]}" -X POST "$BASE/api/campaigns" -d "{\"surveyId\":$SURVEY,\"name\":\"Labeling example\"}")
CID=$(jq -r .id <<<"$CAMPAIGN"); TOKEN=$(jq -r .shareToken <<<"$CAMPAIGN")
# the anonymous link is off for a new campaign; the example answers through it
curl -fsS "${AUTH[@]}" -X PUT "$BASE/api/campaigns/$CID" -d '{"openLinkEnabled":true}' >/dev/null
FORM=$(curl -fsS "$BASE/r/$TOKEN/form")

# turn one dataset row (answers by machine name) into the submission body
python3 - "$DIR/responses.jsonl" "$FORM" "$BASE/r/$TOKEN/responses" <<'PY'
import json, sys, urllib.request
rows = [json.loads(l) for l in open(sys.argv[1]) if l.strip()]
form = json.loads(sys.argv[2])
qs = [q for s in form["sections"] for q in s["questions"]]
for row in rows:
    answers = []
    for q in qs:
        if q["qid"] not in row: continue
        v = row[q["qid"]]; a = {"questionId": q["id"]}
        if q["type"] == "SINGLE_CHOICE":
            a["optionId"] = next(o["id"] for o in q["options"] if o["text"].lower() == str(v).lower())
        elif q["type"] in ("RATING", "NPS", "YES_NO"): a["value"] = str(v)
        else: a["text"] = v
        answers.append(a)
    req = urllib.request.Request(sys.argv[3], json.dumps({"answers": answers}).encode(),
                                 {"Content-Type": "application/json", "X-Respondent": "1"})
    urllib.request.urlopen(req).read()
print(f"submitted {len(rows)} responses")
PY

curl -fsS "${AUTH[@]}" "$BASE/api/campaigns/$CID/export?format=csv" -o "$OUT/responses.csv"
curl -fsS "${AUTH[@]}" "$BASE/api/campaigns/$CID/export?format=labelhive" -o "$OUT/labelhive-tasks.jsonl"
curl -fsS "${AUTH[@]}" "$BASE/api/surveys/$SURVEY/schema" -o "$OUT/schema.json"
echo "wrote $OUT/responses.csv, $OUT/labelhive-tasks.jsonl, $OUT/schema.json"
