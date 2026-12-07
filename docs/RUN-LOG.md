# Recorded run (SURVEY-2)

Real output from the built jar (`dev` profile, H2) driven with curl. No browser screenshots: the sandbox has no system libraries for a headless browser, so the builder UI is covered by the vitest suite (jsdom) instead.

## 1. Template -> draft -> publish -> campaign
```
POST /api/surveys {template:nps} -> survey 2, questions:
DRAFT v 1
  58601280-eae1-4a6a-b828-a1bb60f72b4a how_likely_are_you_to_recommend_us_to_a NPS required
  cdb6b284-0dc1-47c2-9af7-4679ea5d1037 what_is_the_main_reason_for_your_score LONG_TEXT 
PUT published?
publish -> HTTP 200
PUT /draft on the published version -> HTTP 409
POST /versions -> draft v2, status DRAFT
POST /duplicate -> title 'Run log NPS (copy)' v 1
```

## 2. Labeling example (scripts/labeling-demo.sh)
```
submitted 60 responses
wrote /tmp/lo2/responses.csv, /tmp/lo2/labelhive-tasks.jsonl, /tmp/lo2/schema.json
$ head -3 labeling-out/responses.csv
submission_id,campaign_id,survey_id,survey_version,submitted_at,respondent,usage,satisfaction,likes,problems,recommend,contact_ok
c8847dd2-a885-4943-a73f-5c01393c069c,2,4,1,2026-12-07T08:39:40.720328Z,,daily,2,Exports time out for big projects.,The team plan is too expensive for what it does.,3,yes
7432fb44-d50e-4288-8bb2-578e0130ad5f,2,4,1,2026-12-07T08:39:40.748573Z,,rarely,2,,The app froze twice while saving.,5,no
$ head -1 labeling-out/labelhive-tasks.jsonl
{"id":"q-2-c8847dd2-a885-4943-a73f-5c01393c069c-likes","source":"questionnaire","data":{"text":"Exports time out for big projects.","field":"likes","survey":"product_feedback_labeling_example_2","campaign":2,"survey_version":1,"submission_id":"c8847dd2-a885-4943-a73f-5c01393c069c"},"label_schema":{"fields":[{"name":"sentiment","type":"single_choice","classes":["positive","neutral","negative"]},{"n
$ wc -l labeling-out/labelhive-tasks.jsonl
69
```

## 3. Rework on PR #10 (screenshots, legacy single choice, cloud-stack compatibility)
- Screenshots: `docs/screenshots/*.png` taken with Playwright 1.65 (chromium headless shell) against the app in
  standalone dev mode. The sandbox lacked system libraries for the browser (no root), so the .debs from the Debian
  mirror were unpacked into a scratch directory and put on `LD_LIBRARY_PATH`; nothing in the repo depends on that.
  Images are real captures of the Event feedback template, not mock-ups.
- Migration: legacy `MULTIPLE_CHOICE` is `SINGLE_CHOICE`; repair marker `survey-2-legacy-single-choice` fixes
  databases migrated by the first build. Tests: `LegacyCampaignMigrationTest`.
- cloud-stack compat: `CloudStackCompatTest` with the payloads `survey-create` builds and the calls
  `survey-results` makes (fixtures in `src/test/resources/cloudstack`).

## 4. SURVEY-3: campaigns, recipient lists, personal links, sending and tracking

Recorded in a real browser (Playwright, headless Chromium) against the running app: `dev` profile (H2), local admin
login, mail going to `scripts/smtp-sink.py` (stands in for Mailpit), the worker's own timer sending the mail. The
script is `backend/src/main/web/screenshots/capture-survey3.mjs`; the images are real captures, not mock-ups. The
walkthrough: publish a survey, opt one address out, import a list, create a campaign, add the list, send, open the
personal link from the captured email, answer half, reload (resume), finish, open the link again, unsubscribe page,
tracking.

| # | What | File |
|---|---|---|
| 1 | Paste CSV, preview ("4 rows loaded, 1 duplicates dropped; skipped: line 7"), editable table with attributes | `survey3-1-list-csv-import.png` |
| 2 | Campaigns grid (actions visible before the long share link) | `survey3-2-campaigns.png` |
| 3 | Send & track, Messages tab: default templates as placeholders, preview with sample data, reminder days | `survey3-3-launch-messages.png` |
| 4 | People & sending: list picked, "4 added (1 opted out and will not be emailed)" | `survey3-4-launch-people.png` |
| 5 | Tracking & delivery log after sending: 3 SENT, the opted-out address never queued | `survey3-5-tracking-after-send.png` |
| 6 | Personal link on a phone (390 px) | `survey3-6-respondent-phone.png`, `survey3-6b-respondent-phone-full.png` |
| 7 | After a reload the saved draft is back (rating 4, Yes, Talks) | `survey3-7-respondent-resumed-draft.png`, `survey3-7b-respondent-page2.png` |
| 8 | Thank-you page; the same link afterwards says it was already answered | `survey3-8-thank-you.png`, `survey3-8b-already-answered.png` |
| 9 | Unsubscribe confirm page (GET changes nothing) | `survey3-9-unsubscribe-confirm.png` |
| 10 | Tracking after one answer: "4 people, 3 invited, 0 started, 1 answered (33%), 1 opted out, 0 failed" | `survey3-10-tracking-after-response.png` |

Running it in a browser found five defects that the unit and MockMvc tests had not, all fixed in this change:

1. **Autosave never fired in a real browser** (so resume never had a draft): `debounce` held the bare `window.setTimeout`
   in an object and called it as a method, which browsers reject ("Illegal invocation"); Node/jsdom accept it. Fixed in
   `respondCore.js`; `respond.test.js` now runs the default timers against a `setTimeout` that checks `this`.
2. Saving the Messages tab with empty fields ("use the defaults") failed with "invite body must contain {{link}}":
   the service validated `""` before treating it as the default. Fixed in `CampaignService`, test
   `blankMessageFieldsMeanDefaultsAndAreAccepted`.
3. The Campaigns grid pushed the actions column (and "Send & track") off screen behind the long share link.
4. The list editor drew an empty badge as a blue dot on every row, and its columns were too narrow to read.
5. The delivery log truncated addresses.

Tests: `mvn test` 257 run, 0 failures, 1 skipped (the Docker-only MySQL test); `npm test` 72 passed. The new `AuthorViewsSmokeTest` builds the campaigns
and list views, the results view and the Send & track dialog against the real beans and database.
**Real MySQL:** `MySqlCampaignFlowTest` (Testcontainers) needs Docker, which this sandbox does not have, so it was
**skipped here and has not been run by me**; `H2MySqlModeCampaignFlowTest` (MySQL dialect, schema upgrade with rows)
ran. `.github/workflows/ci.yml` runs the MySQL test on every pull request. Cloud-stack warehouse and LabelHive wire
formats remain assumed (docs/EXPORT.md).

# SURVEY-4 run notes (responses into the warehouse)

What was run in the agent sandbox (no Docker, no browser):
- `mvn test`: 323 run, 0 failures, 2 skipped (both need Docker: `MySqlCampaignFlowTest`, the new `MySqlOutboxTest`). `npm test`: 72 passed.
- Parquet spike: parquet-hadoop 1.15.2 with the shaded `hadoop-client-api/-runtime` 3.4.1 writes through the `OutputFile` API straight to the response stream with no Hadoop install; `ParquetDownloadTest` reads the bytes back with the Parquet reader.
- `ResponseSinkIdempotencyTest`, `WarehouseSchemaEvolutionTest`, `DimensionSyncTest` run the sink against an in-memory warehouse; `TrinoLakeWriterTest` checks the SQL text.

**Not run here:** `TrinoWarehouseIT` (needs `scripts/warehouse-stack.sh up wait`; skips without Trino), the stack's image tags and Trino/Nessie catalog properties, `seed.sh`, and the SQL against a real Trino. CI job `warehouse` runs the IT.


## SURVEY-4 rework (review 0): what could and could not be run

**No Docker in the agent sandbox** (`docker: command not found`), so the Nessie + MinIO + Trino stack, `TrinoWarehouseIT`,
`seed.sh` and the generated Trino SQL were **not executed here**. The CI job `warehouse` (`.github/workflows/ci.yml`) runs
`scripts/warehouse-stack.sh up wait` and `mvn -Pwarehouse-it verify`; **its result is a merge precondition** for the person
approving the PR. Changes made without being able to run them: `iceberg.nessie-catalog.client-api-version=V2` added to the
catalog (Trino 455 defaults to V1 while the URI is `/api/v2`), and the empty-map literal rewritten as
`MAP(CAST(ARRAY[] AS array(varchar)), CAST(ARRAY[] AS array(varchar)))` (the `CAST(map() ...)` form relied on an unknown-typed map).

**No browser screenshots:** a headless Chromium is cached but needs system libraries (`libglib-2.0`, `libnss3`, ...) that cannot be
installed here (no root; `apt-get download` finds no package lists). So there is no PNG of the ResultsView buttons; instead the real app
(jar, `dev` profile, `EVENTS_ENABLED=true`) was driven with `scripts/demo-download-run.sh`, output below. `AuthorViewsSmokeTest`
asserts the two buttons exist and point at `/api/campaigns/{id}/download`.
Submission 3 got a 400 in this run (a respondent-side check on that request; the script does not retry); the other four were stored,
and the CSV rows and outbox counts agree (4 rows, 4 UNPUBLISHED events, since no bus is configured).

```
login: 302
survey 4
publish: 200
campaign 4, link http://localhost:8099/r/g3jZquAxDkbhZYkrsZEgpg
submit 1: 201
submit 2: 201
submit 3: 400
submit 4: 201
submit 5: 201
HTTP/1.1 200 
Content-Disposition: attachment; filename="campaign-4-wide.csv"
X-Content-Type-Options: nosniff
Content-Type: text/csv;charset=UTF-8
HTTP/1.1 200 
Content-Disposition: attachment; filename="campaign-4-wide.parquet"
X-Content-Type-Options: nosniff
Content-Type: application/vnd.apache.parquet;charset=UTF-8
HTTP/1.1 400 
--- csv
submission_id,campaign_id,survey_id,survey_version,submitted_at,respondent,how_would_you_rate_the_event_overall,would_you_attend_again,what_put_you_off,what_did_you_enjoy_most,how_did_you_hear_about_the_event,how_did_you_hear_about_the_event_other,when_would_suit_you_for_the_next_one,anything_else_you_would_like_to_tell_us
57721751-8cb3-4348-a514-340ca9b42d13,4,4,1,2026-12-07T19:39:00.169057Z,,3,yes,,"[""talks"",""networking""]",colleague,,2026-02-15,"'=Answer 1, with a comma"
01a4008e-4c70-4aff-8a7e-6931bf95b47c,4,4,1,2026-12-07T19:39:03.541511Z,,4,yes,,"[""talks""]",social_media,,2026-03-15,"'=Answer 2, with a comma"
bdaa50ce-16c6-450c-967c-e48311eae99e,4,4,1,2026-12-07T19:39:10.184757Z,,2,yes,,"[""talks""]",email,,2026-05-15,"'=Answer 4, with a comma"
2cd05092-07a6-4cf0-a218-93bd50659d44,4,4,1,2026-12-07T19:39:13.515956Z,,3,yes,,"[""talks"",""networking""]",colleague,,2026-06-15,"'=Answer 5, with a comma"
--- parquet
-rw-r--r-- 1 dev dev 4247 Dec  7 19:39 /tmp/dl/campaign-4.parquet
PAR1
PAR1
--- outbox
{"pending":0,"sent":0,"failed":0,"unpublished":4,"oldestPendingSeconds":null,"enabled":true,"busConfigured":false,"buildFailures":0}```

Parquet content is verified by `ParquetDownloadTest` (reads the bytes back with the Parquet reader); here only the `PAR1` magic at both ends was checked.

Other fixes from the review: `OutboxService.record` now guards only event building (a persistence error is no longer swallowed inside the
respondent's transaction); the retention purge also covers UNPUBLISHED rows in warehouse-only mode (once the sink checkpoint has passed
them); backfill pages by a submission-id cursor; an unreadable `WAREHOUSE_PSEUDONYM_SALT_FILE` is named in the startup error; new tests
`ResponseEventFactoryTest`, `WarehouseSchedulerTest`, `TrinoClientTest`. `mvn test`: 334 run, 0 failures, 2 skipped (Docker).
