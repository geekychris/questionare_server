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
