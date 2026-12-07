#!/usr/bin/env bash
# SURVEY-4 evidence run without a browser: sign in, create a survey from a template, publish, make a campaign,
# submit responses through the real /r/<token> link, then download the campaign as CSV and Parquet.
#   BASE=http://localhost:8099 ADMIN_PW=... OUT=/tmp/dl scripts/demo-download-run.sh
set -euo pipefail
BASE=${BASE:-http://localhost:8099}; ADMIN_PW=${ADMIN_PW:?}; OUT=${OUT:-/tmp/dl}
mkdir -p "$OUT"; J=$OUT/cookies.txt; rm -f "$J"
tok() { curl -s -b "$J" -c "$J" "$BASE/login" | grep -o 'csrf" type="hidden" value="[^"]*' | sed 's/.*value="//' | head -1; }
printf %s "$ADMIN_PW" | curl -s -o /dev/null -b "$J" -c "$J" -w "login: %{http_code}\n" --data-urlencode "username=admin" --data-urlencode "password@-" --data-urlencode "_csrf=$(tok)" "$BASE/login"
csrf() { curl -s -b "$J" -c "$J" "$BASE/api/csrf" | python3 -c 'import sys,json;d=json.load(sys.stdin);print(d["headerName"]+": "+d["token"])'; }
api() { local m=$1 p=$2; shift 2; curl -s -b "$J" -c "$J" -H "$(csrf)" -H 'Content-Type: application/json' -X "$m" "$BASE$p" "$@"; }
SID=$(api POST /api/surveys -d '{"title":"Customer feedback 2026","template":"event_feedback"}' | python3 -c 'import sys,json;print(json.load(sys.stdin)["id"])')
echo "survey $SID"; api POST /api/surveys/$SID/publish -o /dev/null -w "publish: %{http_code}\n"
CID=$(api POST /api/campaigns -d "{\"surveyId\":$SID,\"name\":\"Spring pulse\",\"openLinkEnabled\":true}" | python3 -c 'import sys,json;print(json.load(sys.stdin)["id"])')
TOKEN=$(api GET /api/campaigns/$CID/share | python3 -c 'import sys,json;print(json.load(sys.stdin)["token"])')
echo "campaign $CID, link $BASE/r/$TOKEN"
for n in 1 2 3 4 5; do
  FORM=$(curl -s "$BASE/r/$TOKEN/form"); sleep 3.2   # single-use stamp, at least 3 s of filling
  BODY=$(python3 - "$n" <<PY
import sys,json
n=int(sys.argv[1]); form=json.loads('''$FORM''')
a=[]
for s in form["sections"]:
    for q in s["questions"]:
        t=q["type"]
        if t=="RATING": a.append({"questionId":q["id"],"value":str(2+n%4)})
        elif t=="YES_NO": a.append({"questionId":q["id"],"value":"yes"})
        elif t=="MULTIPLE_CHOICE": a.append({"questionId":q["id"],"optionIds":[o["id"] for o in q["options"][:1+n%2]]})
        elif t=="OTHER": a.append({"questionId":q["id"],"optionId":q["options"][n%len(q["options"])]["id"]})
        elif t=="DATE": a.append({"questionId":q["id"],"value":"2026-0%d-15"%(n+1)})
        elif q.get("showIf"): continue
        else: a.append({"questionId":q["id"],"text":"=Answer %d, with a comma"%n})
print(json.dumps({"answers":a,"stamp":form["stamp"],"website":""}))
PY
)
  curl -s -o /dev/null -w "submit $n: %{http_code}\n" -H 'X-Respondent: 1' -H 'Content-Type: application/json' -d "$BODY" "$BASE/r/$TOKEN/responses"
done
curl -s -b "$J" -D - -o "$OUT/campaign-$CID.csv" "$BASE/api/campaigns/$CID/download?format=csv" | grep -iE "^HTTP|content-(type|disposition)"
curl -s -b "$J" -D - -o "$OUT/campaign-$CID.parquet" "$BASE/api/campaigns/$CID/download?format=parquet" | grep -iE "^HTTP|content-(type|disposition)"
curl -s -b "$J" -D - -o /dev/null "$BASE/api/campaigns/$CID/download?format=xlsx" | head -1
echo "--- csv"; cat "$OUT/campaign-$CID.csv"
echo "--- parquet"; ls -l "$OUT/campaign-$CID.parquet"; head -c4 "$OUT/campaign-$CID.parquet"; echo; tail -c4 "$OUT/campaign-$CID.parquet"; echo
echo "--- outbox"; api GET /api/admin/events/status
