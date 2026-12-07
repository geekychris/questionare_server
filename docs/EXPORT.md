# Exporting responses

`GET /api/campaigns/{id}/export` (owner or admin; session or API token) streams a page of submissions.

| parameter | |
|---|---|
| `format` | `csv` (default), `jsonl`, `labelhive` |
| `shape` | `wide` (one row per submission; default) or `long` (one row per answer); csv and jsonl |
| `after`, `limit` | cursor paging. The `X-Next-Cursor` response header is the `after` for the next page; empty when done |
| `field` | labelhive: machine name of the one question to label (default: every free-text question) |

Wide columns: `submission_id, campaign_id, survey_id, survey_version, submitted_at, respondent`, then one column per machine name.
`respondent` is empty for anonymous answers, `user:<sub>` for sign-in campaigns and a pseudonym `r-<id>` for answers
given through a personal link (the same person always has the same `r-<id>` within a campaign; it can't be turned back into
an email outside the app). **Never an email or a name.** Appended after the answer columns, only when they apply:
`edited_at` (campaigns that allow edits; empty if never edited) and `attr_<key>` (campaigns with "carry
attributes": the recipient's list attributes, keys sorted, the same columns on every page).
Multiple-choice cells are JSON arrays; "other" answers add `<name>_other`. Cells starting with `= + - @`, a tab or a CR are
prefixed with `'` so spreadsheets do not run them.

`GET /api/surveys/{id}/schema` is the column dictionary and a JSON Schema across all published versions with
`firstSeenVersion` per column, so a loader can add columns as versions appear.

Warehouse loop (pseudo):

```bash
after=0
while :; do
  curl -sD h -H "Authorization: Bearer $API_TOKEN" "$BASE/api/campaigns/$ID/export?format=jsonl&limit=1000&after=$after" >> part.jsonl
  after=$(grep -i x-next-cursor h | cut -d' ' -f2 | tr -d '\r'); [ -n "$after" ] || break
done
```

### Warehouse pull loop (runnable)

[examples/warehouse/load.py](examples/warehouse/load.py) is a stdlib-only loader (SQLite stands in for the
warehouse). It keeps the cursor in the database and **upserts by `submission_id`**:

```bash
API_TOKEN=... python3 docs/examples/warehouse/load.py --base https://survey.example.com --campaign 12 --db responses.db
python3 docs/examples/warehouse/load.py --file part.jsonl --db responses.db     # from a saved export
```

An edited submission (campaign option "change answers until close") has its rows replaced, so it comes back
**after the cursor** with new row ids, under the same `submission_id` and with `edited_at` set: loaders must upsert,
not append. The cursor is only returned when a page is full, so a loader re-reads the last page on its next run; upserts make that harmless. Cloud-stack's warehouse and LabelHive wire formats are
not specified anywhere this repository can see, so this pull export stays the contract (and the ASSUMED
format below).

The campaign webhook (`response.created`) sends `schemaVersion: 2`: `survey{id,key,version}`,
`response.answers[]` with `qid`, `machineName`, `optionValue`, `otherText`, and `answersByName`. Version 1
fields are unchanged (additive).

## LabelHive (ASSUMED format)

Nothing in this repository specifies LabelHive's import API, so `format=labelhive` emits a **generic labeling
task**, one JSON object per line per free-text answer:

```json
{"id":"q-12-ab12-problems","source":"questionnaire",
 "data":{"text":"…","field":"problems","survey":"…","campaign":12,"survey_version":1,"submission_id":"ab12",
         "attributes":{"segment":"beta","role":"dev"}},
 "label_schema":{"fields":[{"name":"sentiment","type":"single_choice","classes":["positive","neutral","negative"]},
                           {"name":"topic","type":"multi_choice","classes":["usability","performance","pricing","support","features","other"]}]},
 "metadata":{"question":"…","survey_id":3,"campaign_name":"…","submitted_at":"…"}}
```

`data.attributes` is present only when the campaign carries recipient attributes (and the person has some); it
never holds an email or a name.

**If LabelHive expects another shape, change only `LabelHiveTaskFormatter.java`.** Labels can be joined back
to responses with `data.submission_id` + `data.field`. A worked example with 60 synthetic responses is in
[examples/labeling](examples/labeling/README.md).
