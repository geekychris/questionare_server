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

## Download a whole campaign as one file

`GET /api/campaigns/{id}/download?format=csv|parquet&shape=wide|long` (same owner-or-admin rule as the export; 400 for other
values) streams **every** submission as an attachment (`campaign-<id>-<shape>.<format>`). It walks the cursor pages one transaction
at a time, so memory stays flat. The *Results* page of a campaign has *Download CSV* and *Download Parquet* buttons (wide).

* `csv`: the same cells and formula guard as `/export`; `wide` columns are fixed for the whole file (the survey's columns across all
  published versions, `_other` columns, `edited_at`, `attr_*`).
* `parquet`, `wide`: flat, uncompressed. `submission_id` (required string), `campaign_id`, `survey_id` (int64), `survey_version` (int32),
  `submitted_at`, `respondent` and every other answer column as optional string (multiple choice is a JSON array), except rating and NPS
  columns, which are int64. A column added by a later survey version is null for older rows.
* `parquet`, `long`: the warehouse's `answers` columns (`response_id, campaign_id, survey_id, survey_version, question, question_type,
  value, value_number (double), value_choice`).

The respondent in a download is the same `r-<id>` as in `/export`, not the warehouse pseudonym. Warehouse pseudonyms are per-campaign HMAC `p-...` ids and deliberately do not join with `r-<id>` (see [WAREHOUSE.md](WAREHOUSE.md#pseudonyms-p--in-the-warehouse-r-id-in-the-csv-export)).

**Preferred feed for a warehouse:** the event + sink path in [WAREHOUSE.md](WAREHOUSE.md) (incremental, idempotent, no polling by the
consumer). The pull loop below stays for people without the bus.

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

## LabelHive

**Live integration (recommended):** create the labelling job from the results page and get the labels back
automatically: [LABELING.md](LABELING.md). It uses LabelHive's REST API (bulk import by external id, results), not this file.

**File format (ASSUMED):** `format=labelhive` is a generic task file for tools that load files. It is not LabelHive's REST
shape, which the live integration above speaks. It emits a **generic labeling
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
