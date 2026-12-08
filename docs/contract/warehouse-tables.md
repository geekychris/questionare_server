# Warehouse tables

Generated from `ResponseContract` / `WarehouseTables` — do not edit by hand (`mvn -Dcontract.write=true test -Dtest=ResponseContractTest`). Catalog `iceberg`, schema `surveys` by default.

PII classes: `none`, `pseudonymous-identifier`, `quasi-identifier`, `may-contain-pii`. Email addresses and names are never in any table.

## surveys

One row per survey (the definition). Key: `survey_id`.

| column | type | pii | description |
|---|---|---|---|
| `survey_id` | `bigint` | none | Survey id |
| `survey_key` | `varchar` | none | Stable key of the survey |
| `name` | `varchar` | none | Survey title |
| `description` | `varchar` | none | Survey description |
| `created_at` | `timestamp(6) with time zone` | none | When the survey was created |
| `row_hash` | `varchar` | none | Hash of the row, so unchanged rows are not rewritten |

## questions

One row per question per survey version. Key: `survey_id, survey_version, qid`.

| column | type | pii | description |
|---|---|---|---|
| `survey_id` | `bigint` | none | Survey id |
| `survey_version` | `integer` | none | Survey version number |
| `qid` | `varchar` | none | Question id within the version |
| `machine_name` | `varchar` | none | Stable column name of the question across versions |
| `question_type` | `varchar` | none | SINGLE_CHOICE, MULTIPLE_CHOICE, RATING, NPS, SHORT_TEXT, LONG_TEXT, YES_NO, DATE or OTHER |
| `text` | `varchar` | none | Question text |
| `required` | `boolean` | none | Whether an answer is required |
| `order_index` | `integer` | none | Position within the survey |
| `option_codes` | `varchar` | none | Comma-separated option value codes, for choice questions |
| `row_hash` | `varchar` | none | Hash of the row |

## campaigns

One row per campaign (a survey sent to a list of people, or an open link). Key: `campaign_id`.

| column | type | pii | description |
|---|---|---|---|
| `campaign_id` | `bigint` | none | Campaign id |
| `survey_id` | `bigint` | none | Survey id |
| `survey_version` | `integer` | none | Survey version the campaign runs |
| `name` | `varchar` | none | Campaign name |
| `start_date` | `timestamp(6) with time zone` | none | Opens at |
| `end_date` | `timestamp(6) with time zone` | none | Closes at |
| `status` | `varchar` | none | open, scheduled or closed (as of the last sync) |
| `require_login` | `boolean` | none | Respondents must sign in |
| `allow_edit` | `boolean` | none | Respondents may edit their answers |
| `carry_attributes` | `boolean` | none | Recipient attributes travel with responses |
| `created_at` | `timestamp(6) with time zone` | none | When the campaign was created |
| `row_hash` | `varchar` | none | Hash of the row |

## recipients

One row per recipient of a personal-link campaign, pseudonymous. Key: `campaign_id, recipient_pseudonym`.

| column | type | pii | description |
|---|---|---|---|
| `campaign_id` | `bigint` | none | Campaign id |
| `recipient_pseudonym` | `varchar` | pseudonymous-identifier | Campaign-scoped pseudonym; never an email or a name |
| `status` | `varchar` | none | PENDING, INVITED, STARTED, RESPONDED, OPTED_OUT or BOUNCED |
| `invited_at` | `timestamp(6) with time zone` | none | When the invitation was sent |
| `responded_at` | `timestamp(6) with time zone` | none | When the recipient responded |
| `reminder_count` | `integer` | none | Reminders sent |
| `attributes` | `map(varchar, varchar)` | quasi-identifier | Segment attributes, only for campaigns that carry attributes |
| `row_hash` | `varchar` | none | Hash of the row |

## responses

One row per response, at its latest revision. Key: `response_id`.

| column | type | pii | description |
|---|---|---|---|
| `response_id` | `varchar` | none | Response (submission) id |
| `campaign_id` | `bigint` | none | Campaign id |
| `survey_id` | `bigint` | none | Survey id |
| `survey_version` | `integer` | none | Survey version answered |
| `respondent_id` | `varchar` | pseudonymous-identifier | Campaign-scoped pseudonym; null for anonymous open-link responses |
| `submitted_at` | `timestamp(6) with time zone` | none | When the response was first submitted |
| `edited_at` | `timestamp(6) with time zone` | none | When it was last edited, if ever |
| `revision` | `integer` | none | Revision loaded (1 = as first submitted) |
| `attributes` | `map(varchar, varchar)` | quasi-identifier | Recipient attributes, only for campaigns that carry attributes |
| `last_event_id` | `varchar` | none | Id of the event this row was loaded from |
| `loaded_at` | `timestamp(6) with time zone` | none | When the sink wrote the row |

## answers

Long format: one row per answer (per picked option for multiple choice). Key: `response_id, question`.

| column | type | pii | description |
|---|---|---|---|
| `response_id` | `varchar` | none | Response id |
| `campaign_id` | `bigint` | none | Campaign id |
| `survey_id` | `bigint` | none | Survey id |
| `survey_version` | `integer` | none | Survey version answered |
| `question` | `varchar` | none | Question machine name |
| `question_type` | `varchar` | none | Question type |
| `value` | `varchar` | may-contain-pii | The answer as text (free text can contain personal data) |
| `value_number` | `double` | none | Numeric answer (rating, NPS), else null |
| `value_choice` | `varchar` | none | Picked option's value code, else null; one row per picked option |

## response_labels

One row per labelled answer. SELECT ... FROM responses r JOIN response_labels l ON l.response_id = r.response_id. Key: `response_id, question, labeling_run_id`.

| column | type | pii | description |
|---|---|---|---|
| `response_id` | `varchar` | none | Response id; joins to responses.response_id and answers.response_id |
| `question` | `varchar` | none | Machine name of the labelled question (answers.question) |
| `labeling_run_id` | `bigint` | none | Labelling run (one LabelHive job) that produced the label |
| `campaign_id` | `bigint` | none | Campaign id |
| `survey_id` | `bigint` | none | Survey id |
| `template_type` | `varchar` | none | LabelHive template: MULTIPLE_CHOICE, SPAN_ANNOTATION or FREE_TEXT |
| `label` | `varchar` | may-contain-pii | Consensus label: the choice, comma-joined choices, the spans as JSON, or the written summary |
| `label_json` | `varchar` | may-contain-pii | The consensus answer as JSON, as LabelHive returned it |
| `agreement` | `double` | none | Mean pairwise agreement of the workers on this item, 0 to 1; null with fewer than two judgments |
| `n_judgments` | `integer` | none | Judgments the label is based on |
| `is_gold` | `boolean` | none | The item was a gold (known-answer) item |
| `gold_correct` | `boolean` | none | For a gold item: the consensus matched the known answer; else null |
| `status` | `varchar` | none | PARTIAL (job still running) or FINAL (job completed) |
| `labeled_at` | `timestamp(6) with time zone` | none | When the label was last updated here |
| `row_hash` | `varchar` | none | Hash of the row, so unchanged rows are not rewritten |
