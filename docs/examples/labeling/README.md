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
| `recorded-run.md` | a recorded run of the API calls behind the "Label with LabelHive" dialog, against a stand-in LabelHive (no screenshots could be taken in the build sandbox) |
| `labeled-problems.csv` | the result of the live LabelHive flow below: each "problems" answer with its sentiment label |
| `labelhive-tasks.jsonl` | what `export?format=labelhive` returns for the survey (ids normalised) |

## Run it

```bash
API_TOKEN=secret scripts/labeling-demo.sh http://localhost:8080     # needs curl, jq, python3
```

It imports and publishes the survey, creates a campaign, submits the 60 responses through `/r/<token>` like a
browser would, and writes `labeling-out/{responses.csv,labelhive-tasks.jsonl,schema.json}`.
`LabelingExampleTest` does the same inside the test suite and checks the export against these files.

## Then label

Either send the answers to LabelHive live (next section), or load `labelhive-tasks.jsonl` into a tool that reads files (the file format
is an **assumption**, see ../../EXPORT.md). Compare its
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

## Label it in LabelHive (live)

With LabelHive running and the survey app configured ([../../LABELING.md](../../LABELING.md)): open the campaign's results, **Label with
LabelHive…**, pick the `problems` question, **Sentiment**, 3 judgments, and two gold lines such as
`The team plan is too expensive for what it does. => negative`. Labellers work in LabelHive; the app pulls the result every minute.
`labeled-problems.csv` shows the outcome for this dataset (35 answers, consensus equal to `gold-labels.csv`).
`LabelingExampleTest.labelingTheExampleInLabelHiveGivesTheDocumentedLabels` drives exactly this against a fake LabelHive and checks
the file, and that nothing but the answer text and the question was sent.
