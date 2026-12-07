# Labeling example: product feedback → LabelHive tasks

A small, synthetic, working example (60 responses, no real people).

| file | |
|---|---|
| `survey.json` | the product-feedback survey (a `PUT /api/surveys/{id}/draft` body) |
| `responses.jsonl` | 60 responses, answers keyed by machine name |
| `responses.csv` | the same, as a spreadsheet |
| `gold-labels.csv` | the sentiment (and topic) a person would give each free-text answer, for checking a labeler |
| `recipients.csv` | the 60 people as a recipient list: `name,email,segment,role` (synthetic `example.test` addresses) |
| `labelhive-tasks-with-attributes.jsonl` | the same tasks when the dataset is sent as a campaign to `recipients.csv` with "carry attributes" on: each task has `data.attributes` |
| `labelhive-tasks.jsonl` | what `export?format=labelhive` returns for the survey (ids normalised) |

## Run it

```bash
API_TOKEN=secret scripts/labeling-demo.sh http://localhost:8080     # needs curl, jq, python3
```

It imports and publishes the survey, creates a campaign, submits the 60 responses through `/r/<token>` like a
browser would, and writes `labeling-out/{responses.csv,labelhive-tasks.jsonl,schema.json}`.
`LabelingExampleTest` does the same inside the test suite and checks the export against these files.

## Then label

Load `labelhive-tasks.jsonl` into LabelHive (format is an **assumption**, see ../../EXPORT.md). Compare its
labels with `gold-labels.csv` (`row` is the line number in `responses.jsonl`, 0-based) and join them to the
warehouse table with `data.submission_id` and `data.field`.

## Send it as a campaign (attributes included)

`responses.jsonl` also has `segment` and `role` per response, and row *i* answers as person *i* of `recipients.csv`.

```bash
# 1. import the list, 2. create a campaign with "carryAttributes", 3. add the people, 4. get the personal links
curl -H "Authorization: Bearer $API_TOKEN" -H "Content-Type: text/csv" --data-binary @recipients.csv \
     "$BASE/api/recipient-lists/import?name=Example%20people"
curl -X POST -H "Authorization: Bearer $API_TOKEN" -H "Content-Type: application/json" \
     -d '{"listIds":[<list id>]}' "$BASE/api/campaigns/<id>/recipients/sync"
curl -X POST -H "Authorization: Bearer $API_TOKEN" "$BASE/api/campaigns/<id>/links" > links.csv     # name,email,link
```

Each person answers at their link (`LabelingExampleTest` does it for all 60). The export then has `respondent`
(`r-<id>`), `attr_role` and `attr_segment`, and every LabelHive task has `data.attributes` such as
`{"segment":"free","role":"admin"}`, so a labeler can be checked per segment. The email never leaves the app.
With API tokens the API calls need the CSRF header only for browser sessions, as everywhere else.
