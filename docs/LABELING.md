# Labelling survey answers in LabelHive (SURVEY-5)

Turn the free-text answers of a campaign into a [LabelHive](https://github.com/geekychris/labelhive) labelling job in a few
clicks, then get the agreed labels back: shown next to each response, and in the warehouse as the `response_labels` Iceberg table,
joinable to `responses` on `response_id`.

```
campaign responses ──(selected answer text + pseudonymous item id)──▶ LabelHive job  ◀── workers label, gold items check them
        ▲                                                                   │
        └──── labels, agreement, gold accuracy (poll every 60 s / "Pull labels now") ──┘
                │
                └──▶ response_labels (Iceberg)  ⋈  responses ON response_id
```

## Set up (once)

Off by default. You need LabelHive (this change needs its V11 release: bulk import, results and service tokens) and:

1. In LabelHive, as an admin, issue a **service token**: `POST /api/tokens {"name":"survey-app"}` (shown once). It can create jobs and act
   only on jobs it created. See LabelHive `docs/AUTH.md`.
2. Give the survey app the token and the URL:

| setting | env | |
|---|---|---|
| `app.labelhive.enabled` | `LABELHIVE_ENABLED=true` | the switch |
| `app.labelhive.base-url` | `LABELHIVE_URL` | e.g. `https://labelhive.example.com` |
| `app.labelhive.token` / `token-file` | `LABELHIVE_API_TOKEN` / `LABELHIVE_API_TOKEN_FILE` | the file is read on each call, so rotation needs no restart |
| `app.labelhive.poll-millis` | `LABELHIVE_POLL_MILLIS` | default 60000 |
| `app.labelhive.timeout-millis` | `LABELHIVE_TIMEOUT_MILLIS` | default 15000 |

3. Set `WAREHOUSE_PSEUDONYM_SALT` (or `_FILE`): item ids are HMACs keyed by it. Without it labelling is refused with a clear message.
   Keep it stable: changing it changes every item id.

Warehouse side: nothing more. With the Iceberg sink on ([WAREHOUSE.md](WAREHOUSE.md)) the labels follow on the next pass; an existing
warehouse gets the new table through migration v2.

## Use it

**Results page → "Label with LabelHive…"** (owner or admin; the button shows when the integration is on).

1. **Questions**: the free-text questions to label. One LabelHive job is created per question.
2. **What should labellers do?**

| choice | LabelHive template | what a worker does |
|---|---|---|
| Sentiment | `MULTIPLE_CHOICE`, single select: positive / neutral / negative / mixed | picks one |
| Topic | `MULTIPLE_CHOICE`, `allowMultiple`, your topics (at least two) | picks every topic that applies; consensus is per-topic majority |
| Span | `SPAN_ANNOTATION`, your label (default "mention") | highlights the part that mentions it |
| Summary | `FREE_TEXT` | writes a one-sentence summary |

3. **Judgments per item** (default 3): how many workers label each answer. **Instructions**: shown to workers.
4. **Gold examples** (optional), one per line, `example text => expected answer`: LabelHive mixes them in, and a worker who
   gets them wrong loses trust. Sentiment: `Delivery was late => negative`. Topic: `... => price, service`. Span: `... => 0-8:delivery; 20-30:price`
   (character offsets). Summary: `... => the expected summary`.
5. **Create labelling job**. The runs appear on the results page with state, progress, agreement and gold accuracy; **Pull labels now**
   fetches on demand, and a failed run has **Retry** (safe: nothing is duplicated).

Over the API: `POST /api/campaigns/{id}/labeling-runs`, `GET …/labeling-runs`, `GET /api/labeling-runs/{id}`, `POST …/{id}/pull`, `POST …/{id}/retry`, `POST …/{id}/push-new`,
`GET /api/campaigns/{id}/labels` ([openapi.yaml](../backend/openapi.yaml)).

### Run states

`PUSHING` (job and items being sent) → `RUNNING` (waiting for workers; labels arrive as `PARTIAL`) → `COMPLETED` (every non-gold item has
its judgments; the labels become `FINAL`). `FAILED` means the push failed (see `lastError`); retry.

### One run per question; pushing new answers

A campaign has at most one run per question, in any state. Creating a second one (even with another template) answers **409** with
`{message, existingRunId, existingRuns}`; the dialog shows the reason. To label answers that arrived later, use **Push new answers** on the
run (`POST /api/labeling-runs/{id}/push-new`): it sends only the answers not yet sent, in `FAILED`, `RUNNING` and `COMPLETED` runs (409
while `PUSHING`). A `COMPLETED` run that gets new answers returns to `RUNNING`. **Retry** (FAILED only) also sends only what has not gone out.

### Opt-outs

Answers of recipients who opted out or whose address is on the suppression list are never sent, whether they answered before or after
opting out; this holds on create, push-new and retry. Drafts (unsubmitted) are never sent; answers from the anonymous open link are. Units
already sent before someone opted out are not recalled (LabelHive cannot delete by external id) and stay in the job.

## What leaves the survey app

Only what `LabelItemBuilder` allows, per answer: `{"text": <the answer>, "question": <the question text>}`, under an item id such as
`lbl-3f9a…` (HMAC of campaign, submission and question: campaign-scoped, so LabelHive cannot link two answers of one person nor a person
across campaigns). The map from item id back to the response exists only here. **Never sent**: email addresses, names, recipient ids,
submission ids, links, recipient attributes (unless opted in, below).

- **Answer text can itself hold personal data.** Email addresses and phone numbers in it are replaced by `[email]` / `[phone]` by default
  (best effort: names or addresses typed in the text are not detected, and the phone pattern can also hit long digit strings such as order numbers, which then show as `[phone]`). Untick the box in the dialog (`redact: false`) to send the text as it is.
- **Recipient attributes are opt-in, per run.** For a campaign that carries attributes, tick "Also send recipient attributes" and name the
  keys. Only those keys go, with the text. The choice, who made it and when, are recorded on the run. `email`, `name`, `id`, `recipient_id`
  and similar keys are refused whatever the opt-in. A campaign that does not carry attributes cannot opt in.
- LabelHive's results to us carry no worker identities either.

## What comes back

Per answer: the consensus label (`label`), `agreement` (mean pairwise agreement of the workers, 0–1), `judgments`, whether it was a gold item
and whether the consensus matched it, and `status` PARTIAL / FINAL. Per run: mean agreement and gold accuracy (null with no gold attempts).

- **Per response**: `GET /api/responses/user/{userId}` → each answer has `labels[]`; the results page shows `answer → [label]`; `GET /api/campaigns/{id}/labels`.
- **Warehouse**: table `response_labels`, key `(response_id, question, labeling_run_id)`, columns in [contract/warehouse-tables.md](contract/warehouse-tables.md)
  (`label`, `label_json`, `agreement`, `n_judgments`, `is_gold`, `gold_correct`, `status`, `labeled_at`). Rows are written by the warehouse pass with
  `MERGE` keyed by the row hash, so repeating it changes nothing; changed labels (PARTIAL → FINAL) update in place. With no warehouse configured the rows
  stay queued (`warehouse_synced_at` null) until one is.

```sql
-- every response with its label, agreement and gold flag
SELECT r.response_id, a.value AS answer, l.label, l.agreement, l.is_gold, l.status
FROM iceberg.surveys.responses r
JOIN iceberg.surveys.response_labels l ON l.response_id = r.response_id
JOIN iceberg.surveys.answers a ON a.response_id = r.response_id AND a.question = l.question
WHERE l.status = 'FINAL' ORDER BY l.agreement;

-- sentiment by segment
SELECT element_at(r.attributes, 'segment') AS segment, l.label, count(*) AS n
FROM iceberg.surveys.responses r JOIN iceberg.surveys.response_labels l ON l.response_id = r.response_id
WHERE l.template_type = 'MULTIPLE_CHOICE' GROUP BY 1, 2 ORDER BY 1, 2;
```

`label` can contain personal data (a written summary): it is classed `may-contain-pii` in the data contract, like `answers.value`.

## Working example

[examples/labeling](examples/labeling/README.md): 60 synthetic responses; label the "problems" answers as sentiment with two gold items;
`labeled-problems.csv` is the result. `LabelingExampleTest` runs it against a fake LabelHive, so it is checked on every build.

### Items LabelHive does not accept

LabelHive reports rows it rejects (for instance a gold answer its template refuses) or locks (already judged, content changed). The run
then goes **FAILED** with a summary in `lastError` such as `LabelHive did not accept 1 of 36 items: ...`; only the accepted items count
as pushed, and **Retry** re-sends everything (idempotent by item id). Gold answers are checked against the preset when the run is created,
so a bad one is a 400 before anything is sent. Only a FAILED run can be retried.

## Troubleshooting

| symptom | cause |
|---|---|
| no "Label with LabelHive…" button | `LABELHIVE_ENABLED` is not true, or URL / token missing |
| "The pseudonym salt is not set" | set `WAREHOUSE_PSEUDONYM_SALT` |
| run `FAILED`, `lastError` "returned 401" | the service token is wrong or revoked; fix it, **Retry** |
| run `FAILED`, "returned 403" | a token that is not a SERVICE token, or LabelHive is older than the V11 release |
| run `FAILED`, "timed out" / "failed (ConnectException)" | LabelHive unreachable; **Retry** when it is back |
| labels stay empty | workers have not judged yet (the run shows items done); open the job in LabelHive |
| `response_labels` empty in Trino | the warehouse pass has not run; check `app.warehouse.url` and [WAREHOUSE.md](WAREHOUSE.md) |
