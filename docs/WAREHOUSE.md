# Responses into the warehouse (SURVEY-4)

Every response is published as a CloudEvent and loaded into Iceberg tables that Trino can query. Respondents never
sign in; nothing here changes what they see. **Everything is off by default**: with no `EVENTS_*` or `WAREHOUSE_*`
settings the app behaves as before.

```
 respondent ──submit──▶ user_responses ─┐ (one DB transaction)
                                         └▶ event_outbox ──▶ EventDispatcher ──▶ HTTP CloudEvents ingress  (EVENTS_URL)
                                                  │                         └──▶ Kafka topic              (EVENTS_KAFKA_BOOTSTRAP)
                                                  │ seq > checkpoint
                                                  ▼
 app DB (surveys, campaigns, recipients) ──▶ WarehouseSink ──JDBC──▶ Trino ──▶ Iceberg tables (Nessie catalog, MinIO files)
                                                  │
                                       warehouse_checkpoint (app DB)
```

* **Outbox:** `event_outbox` is written in the same transaction as the answers (`RespondentService.submit` and
  `submitPersonal`), so a stored response always has its event and a bus outage loses nothing. If the event cannot be
  *built* (a bug), the failure is logged and counted (`GET /api/admin/events/status` → `buildFailures`) and the respondent
  still gets their answer saved; `POST /api/admin/events/backfill` recovers it.
* **Publisher:** `EventDispatcher` polls every 2 s. A 2xx (or a Kafka ack) marks the row `SENT`. A failure keeps it `PENDING`
  with backoff (10 s, 1 min, 5 min, then 30 min), and after `EVENTS_MAX_ATTEMPTS` (12) it becomes `FAILED` and waits for
  `POST /api/admin/events/requeue`. With events enabled but no bus configured, rows are stored as `UNPUBLISHED` (the sink
  reads them anyway). One replica is assumed, like the webhooks.
* **Sink:** `WarehouseScheduler` (every `WAREHOUSE_POLL_MILLIS`, 30 s) reads the outbox after its checkpoint, so it works with
  or without a bus. It talks to **Trino over JDBC** and lets Trino's Iceberg connector write the tables (the app carries
  no Iceberg or Hadoop-for-tables code, and "queryable from Trino" is true by construction).

## Event

`type: survey.response.submitted`, CloudEvents 1.0. Structured mode over HTTP (`Content-Type: application/cloudevents+json`,
`Idempotency-Key: <event id>`, `Authorization: Bearer <token from EVENTS_TOKEN_FILE>`); binary mode on Kafka (`ce_*` headers,
key = campaign id, value = the `data` JSON, `acks=all`, idempotent producer).

```json
{
  "specversion": "1.0",
  "id": "7c3a4d1e-5b0e-5e3f-9d38-0a6f6a1b2c3d",
  "type": "survey.response.submitted",
  "source": "/surveys/12",
  "subject": "5c5de0eb-c25f-51c3-ac9e-2e651283e58f",
  "time": "2026-12-07T10:15:00Z",
  "datacontenttype": "application/json",
  "dataschema": "https://data-steward.hitorro.com/schemas/surveys/survey-response/1",   // EVENTS_DATASCHEMA; default urn:questionnaire:schema:survey-response:1
  "data": {
    "responseId": "5c5de0eb-c25f-51c3-ac9e-2e651283e58f",
    "surveyId": 12, "surveyKey": "product-pulse", "surveyVersion": 2, "campaignId": 31,
    "respondentId": "p-49fd2ab7db765aa797d6d43aa538e247",
    "submittedAt": "2026-12-07T10:15:00Z", "revision": 1, "editedAt": null,
    "attributes": {"segment": "beta"},
    "answers": {"nps": 9, "why": "Search is fast.", "would_pay_more": "yes"},
    "answerRows": [
      {"question": "nps", "questionType": "NPS", "value": "9", "valueNumber": 9.0, "valueChoice": null},
      {"question": "why", "questionType": "SHORT_TEXT", "value": "Search is fast.", "valueNumber": null, "valueChoice": null}
    ]
  }
}
```

* `id` is a **UUIDv5 of `submissionId/revision`**, so retries and backfills carry the same id and receivers dedupe on it.
* An edit (campaigns that allow edits) emits a **new event with `revision + 1` and the same `responseId`**; the warehouse keeps the latest.
* `respondentId` is a pseudonym (below); `null` for anonymous open-link responses. `attributes` is present only when the
  campaign "carries attributes". A multiple-choice answer is a list in `answers` and one `answerRow` per picked option.
  The free text of an "other" option is `<name>_other`.
* **Never** an email, a name or a raw sign-in subject (a test scans serialized events for them).
* The contract is [contract/survey-response.v1.schema.json](contract/survey-response.v1.schema.json), additive-only within `/1`.

The cloud-stack **event ingress endpoint is not part of this repository**: this app ships the client and the request shape
above. Point `EVENTS_URL` at it when it exists, or use Kafka directly.

## Pseudonyms and the salt

`respondentId` / `recipient_pseudonym` = `p-` + the first 16 bytes (hex) of `HMAC-SHA256(salt, "c<campaignId>:r<recipientId>")`
(`":u<sub>"` for sign-in campaigns). It is **scoped per campaign**: one person has different pseudonyms in two campaigns,
so the warehouse cannot join them. The salt is `WAREHOUSE_PSEUDONYM_SALT` or `WAREHOUSE_PSEUDONYM_SALT_FILE` (a mounted Secret).

* Events and the sink **refuse to start with a blank salt** — a salt that changed per restart would silently break continuity.
* **Do not rotate it.** Rotation gives every respondent a new pseudonym: old and new rows of the same person no longer match
  and `recipients` rows are re-created under new keys. If you must, truncate and rebuild the warehouse (below).

### Pseudonyms: `p-...` in the warehouse, `r-<id>` in the CSV export

* Every respondent in the warehouse and in events is a **per-campaign HMAC pseudonym** `p-...`, keyed by the salt above and
  derived from the campaign and the respondent. The same person in two campaigns gets two unrelated `p-` ids.
* The CSV/Parquet export (`/export`, downloads) labels respondents `r-<id>`. That id is an internal number; it never appears in the warehouse.
* The two are **deliberately not joinable**: nothing in the warehouse lets you map a `p-` id back to an `r-<id>`, a person or an email,
  and no query should try. Do not add a mapping table. If you need to reconcile an export with the warehouse, join on `campaign_id`
  and the submission/response id, not on the respondent id.

## Warehouse tables

Catalog `iceberg`, schema `surveys` (`WAREHOUSE_CATALOG`, `WAREHOUSE_SCHEMA`), Parquet files. Columns, keys and their PII
classes are generated into [contract/warehouse-tables.md](contract/warehouse-tables.md).

| table | one row per | filled from |
|---|---|---|
| `surveys` | survey | app database, `MERGE` on `survey_id` |
| `questions` | question per survey **version** | app database, key `survey_id, survey_version, qid` |
| `campaigns` | campaign | app database |
| `recipients` | recipient of a personal-link campaign: pseudonym, status, invited/responded times, reminders, `attributes` map — **no email, no name** | app database |
| `responses` | response, at its latest revision (`revision`, `last_event_id`) | events |
| `response_labels` | label LabelHive's workers agreed on for one answer (SURVEY-5, schema migration v2): `response_id, question, labeling_run_id, label, label_json, agreement, n_judgments, is_gold, gold_correct, status` — join to `responses` on `response_id`; see [LABELING.md](LABELING.md) | app database (pulled from LabelHive), `MERGE` on the key |
| `answers` | answer (one per picked option): `response_id, campaign_id, survey_id, survey_version, question, question_type, value, value_number, value_choice` | events |

How the sink stays **incremental and idempotent**:

1. Schema: `CREATE ... IF NOT EXISTS` plus a numbered migration list recorded in the table `warehouse_schema_version`
   (`WarehouseTables.MIGRATIONS`; a later version only ever `ALTER TABLE ... ADD COLUMN`, so readers keep working).
2. Dimensions: rows carry a `row_hash`; only new or changed rows are `MERGE`d.
3. Events: reads outbox rows with `seq > checkpoint` in order, in batches of 500 (only rows older than `app.warehouse.lag-seconds`,
   10 s, so a slow transaction's lower `seq` is not skipped), drops duplicate event ids, keeps the highest revision per
   response, then `MERGE`s `responses` (update only when the revision is higher) and **replaces** the `answers` of each response
   (`DELETE` then `INSERT`, so an edited response drops answers it no longer has). A response already loaded at a higher revision
   is left alone. Only then does the checkpoint (table `warehouse_checkpoint` in the **app** database) advance.
4. A crash anywhere before the checkpoint moves just replays the batch to the same final state.
5. A new survey version that adds a question needs no DDL: `answers` is long format; `questions` gets rows for the new version.

To rebuild a wiped warehouse: drop the tables (or the schema), `DELETE FROM warehouse_checkpoint`, and the sink reloads every event
still in the outbox. Sent rows are purged after `EVENTS_RETENTION_DAYS` (14) **only once the sink has read them** (or when
the sink is off), so older history needs `POST /api/admin/events/backfill`, which re-creates events for stored responses that have none.

## Example queries

Run them in Trino ([queries/](examples/warehouse/queries/); the integration test executes these exact files):

```sql
-- response rate by campaign
SELECT c.campaign_id, c.name, count(*) AS recipients, count_if(r.status = 'RESPONDED') AS responded,
       round(100.0 * count_if(r.status = 'RESPONDED') / count(*), 1) AS response_rate_pct
FROM iceberg.surveys.campaigns c JOIN iceberg.surveys.recipients r ON r.campaign_id = c.campaign_id
GROUP BY c.campaign_id, c.name ORDER BY c.campaign_id;

-- NPS by segment (segment is a recipient attribute carried on the response)
SELECT element_at(r.attributes, 'segment') AS segment, count(*) AS responses,
       round(100.0 * (count_if(a.value_number >= 9) - count_if(a.value_number <= 6)) / count(*), 1) AS nps
FROM iceberg.surveys.responses r JOIN iceberg.surveys.answers a ON a.response_id = r.response_id AND a.question_type = 'NPS'
GROUP BY 1 ORDER BY 1;
```

Labels from LabelHive ([LABELING.md](LABELING.md)):

```sql
SELECT r.response_id, a.value AS answer, l.label, l.agreement, l.is_gold
FROM iceberg.surveys.responses r
JOIN iceberg.surveys.response_labels l ON l.response_id = r.response_id
JOIN iceberg.surveys.answers a ON a.response_id = r.response_id AND a.question = l.question;
```

Commit history of a table (Nessie/Iceberg): `SELECT * FROM iceberg.surveys."responses$snapshots"`.

## Configuration

| variable | default | meaning |
|---|---|---|
| `EVENTS_ENABLED` | `false` | record and publish response events |
| `EVENTS_URL` | | HTTP CloudEvents ingress (structured mode) |
| `EVENTS_TOKEN_FILE` | | file with the bearer token for the ingress (read per send) |
| `EVENTS_KAFKA_BOOTSTRAP` | | Kafka bootstrap servers; when set, Kafka is used instead of HTTP |
| `EVENTS_KAFKA_TOPIC` | `survey.responses` | topic |
| `EVENTS_MAX_ATTEMPTS` | `12` | tries before a row is `FAILED` |
| `EVENTS_DATASCHEMA` | `urn:questionnaire:schema:survey-response:1` | URI of the published contract, sent as `dataschema` and used as the schema's `$id` when published (production: the Data Steward URL) |
| `EVENTS_KAFKA_SEND_TIMEOUT_MILLIS` | `3000` | longest one Kafka send may wait (request, delivery and metadata timeouts); a failed send keeps the row `PENDING` for the next try |
| `EVENTS_RETENTION_DAYS` | `14` | how long `SENT` rows are kept (and never before the sink read them) |
| `WAREHOUSE_PSEUDONYM_SALT` / `_FILE` | | **required** when events or the sink are on |
| `WAREHOUSE_TRINO_URL` | | e.g. `jdbc:trino://trino:8080`; empty = sink off |
| `WAREHOUSE_TRINO_USER` / `_PASSWORD_FILE` | `questionnaire` | Trino credentials (password needs HTTPS) |
| `WAREHOUSE_CATALOG`, `WAREHOUSE_SCHEMA` | `iceberg`, `surveys` | where the tables live |
| `WAREHOUSE_POLL_MILLIS` | `30000` | sink interval |
| `DATASTEWARD_URL`, `DATASTEWARD_TOKEN_FILE`, `DATASTEWARD_PROJECT` | `surveys` | publish the contract (below) |

The event dispatcher and the warehouse sink each run on their own single-thread scheduler (`events-sched-*`, `warehouse-sched-*`); mail, webhooks and reminders stay on the default pool of 4. A hung Kafka or Trino therefore cannot delay campaign mail.

Admin endpoints (role admin; `/api/admin/**`): `GET /api/admin/events/status`, `POST /api/admin/events/backfill`,
`POST /api/admin/events/requeue`, `GET /api/admin/contract`, `POST /api/admin/contract/publish`. API tokens are creator-level and cannot call them.

## Data contract and Data Steward

`docs/contract/survey-response.v1.schema.json` (JSON Schema 2020-12) has an `x-pii` class on every field:
`respondentId` = `pseudonymous-identifier`, `attributes` = `quasi-identifier`, answer values = `may-contain-pii`
(free text can hold anything), ids and timestamps = `none`; email, name and the sign-in subject are documented as never present.
It is generated from one Java definition (`ResponseContract`) and a test fails when the committed file differs:
`mvn -Dcontract.write=true test -Dtest=ResponseContractTest`.

**Publishing (ASSUMED API).** Data Steward's API is not documented anywhere this repository can see (DSTEW-19's survey connector is
related). `POST /api/admin/contract/publish` (or the `--publish-contract` startup flag) sends
`PUT $DATASTEWARD_URL/api/projects/surveys/schemas/survey-response` with `{"name","version":1,"format":"json-schema","schema":{…}}`
and a bearer token, only when `DATASTEWARD_URL` and `DATASTEWARD_TOKEN_FILE` are set. The path and body live in one class
(`DataStewardPublisher`); until a person confirms them against Data Steward, treat the committed schema file as the deliverable.
A 4xx/5xx is returned to the admin as 502 and does not affect the app.

## Running it locally

```bash
scripts/warehouse-stack.sh up wait          # MinIO + Nessie + Trino (warehouse/test-stack), Trino on localhost:18080
# or, with the app (the compose files hold no credentials: export random ones first, in the same shell as seed.sh):
export MINIO_ROOT_USER=$(openssl rand -hex 16) MINIO_ROOT_PASSWORD=$(openssl rand -hex 16) WAREHOUSE_PSEUDONYM_SALT=$(openssl rand -hex 32)
docker compose -f docker-compose.yml -f docker-compose.warehouse.yml up --build
docs/examples/warehouse/seed.sh             # 200 sample events + campaigns through the real sink, then the example queries
mvn -f backend/pom.xml -Pwarehouse-it -Dtest=TrinoWarehouseIT verify   # the end-to-end test against the stack (CI job "warehouse")
```

The default `mvn test` needs no Docker: the sink's logic is tested against an in-memory warehouse and a recording SQL executor;
`TrinoWarehouseIT` (tag `warehouse-it`) skips with a message when Trino is not reachable.

### Labeling

The free-text answers are in `answers` (`question_type IN ('SHORT_TEXT','LONG_TEXT')`); `queries/free-text-for-labeling.sql` selects
them ready for a labeling tool, and the seed data has text for it. The pull export's `format=labelhive` and the example datasets in
[examples/labeling](examples/labeling/README.md) are unchanged.

## Privacy

Email addresses and names stay in the app database. Events and tables carry a campaign-scoped pseudonym, answers, and — only for
campaigns that choose "carry attributes" — the recipient's attributes (for example a segment), which can narrow a person down and
are classed `quasi-identifier`. Free-text answers can contain personal data; they are classed `may-contain-pii`. Treat the
warehouse with the same access controls as the app database.
