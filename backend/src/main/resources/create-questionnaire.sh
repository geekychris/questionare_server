#!/bin/bash
# Creates the sample "Developer Experience Survey" through the builder API, publishes it and starts a
# campaign. Needs an API token (API_TOKENS=label=token on the server) and jq.
#   API_TOKEN=secret ./create-questionnaire.sh [http://localhost:8080]
set -euo pipefail
BASE="${1:-http://localhost:8080}"
AUTH=(-H "Authorization: Bearer ${API_TOKEN:?set API_TOKEN}" -H "Content-Type: application/json")

echo "Creating the survey from the product_feedback template..."
SURVEY=$(curl -fsS "${AUTH[@]}" -X POST "$BASE/api/surveys" -d '{"title":"Developer Experience Survey","template":"product_feedback"}')
ID=$(echo "$SURVEY" | jq -r '.id')
echo "Survey $ID created; publishing..."
curl -fsS "${AUTH[@]}" -X POST "$BASE/api/surveys/$ID/publish" >/dev/null

echo "Starting a campaign..."
CAMPAIGN=$(curl -fsS "${AUTH[@]}" -X POST "$BASE/api/campaigns" -d "{\"surveyId\":$ID,\"name\":\"Developer Experience Survey\"}")
echo "$CAMPAIGN" | jq '{id, shareUrl}'
