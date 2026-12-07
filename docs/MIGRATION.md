# Migrating to surveys and campaigns (SURVEY-2)

Before: a *campaign* was the survey definition (title, questions) and had a share link.
After: a **survey** is the definition; a **campaign** sends a published version of it to people.

## What happens on first start

1. `LegacyRenameProcessor` (before Hibernate): when a `campaigns` table with a `title` column exists and there
   is no `surveys` table, it is renamed `legacy_campaigns`.
2. Hibernate creates the new tables.
3. `LegacyCampaignMigration` copies, once (marker row `survey-2-split-campaigns` in `schema_migrations`;
   re-running is a no-op):
   - each old campaign → a **survey** with a published **version 1**, and a **campaign** with the **same id and
     the same share token**, so existing links, invites and webhooks keep working;
   - questions, options and existing responses keep their ids; responses get a `submission_id`
     (one per old respondent + campaign), `campaign_id` and `survey_version_id`;
   - question types: the old `MULTIPLE_CHOICE` was **single-select** (the old form sent type `CHOICE` and
     refused repeated answers), so it becomes `SINGLE_CHOICE` (radio buttons; a second answer is refused). Multi-select
     (`MULTIPLE_CHOICE`, checkboxes) is a new builder type and only exists for surveys made in the builder.
     `TEXT` becomes `SHORT_TEXT`; an unset type becomes a single choice when it has options and short text
     otherwise; machine names are generated from the question text (`comments`, `comments_2`).
4. **Repair** (marker `survey-2-legacy-single-choice`, runs once even when step 3 already ran): databases migrated
   by the first SURVEY-2 build kept legacy questions as `MULTIPLE_CHOICE`. The repair sets
   `MULTIPLE_CHOICE` → `SINGLE_CHOICE` only for questions whose `campaign_id` is in `legacy_campaigns`;
   questions made in the builder have no `campaign_id` and are never touched. Stored responses are not changed.

`legacy_campaigns` is **kept** for rollback. To roll back: stop, deploy the old version, `DROP` the new tables
and `ALTER TABLE legacy_campaigns RENAME TO campaigns` (and delete the marker).

## Breaking API change

`/api/campaigns` (with `questions`) is now `/api/surveys`; `/api/campaigns` is the new meaning.
`/api/questions`, `/api/answer-options`, `/api/user-responses`, `PUT /api/campaigns/{id}/questions` are removed.
The webhook payload gained `schemaVersion: 2` (additive).

## Compatibility for the cloud-stack survey functions

cloud-stack's `survey-create` and `survey-results` functions (deploy/questionnaire/functions) still call the old API
until a cloud-stack ticket moves them to the new one. Meanwhile this app accepts what they send:

- `POST /api/campaigns` with `questions` and **no** `surveyId` creates a survey, publishes it (version 1), then a
  campaign pinned to it, in one transaction (a validation or webhook-allowlist error leaves nothing behind). The
  response has the old fields (`id`, `title`, `shareToken`, `shareUrl`, `active`, `requireLogin`, `endDate`,
  `webhookUrl`) plus the `questions` array. Old `MULTIPLE_CHOICE` means pick one, so it becomes `SINGLE_CHOICE`;
  `TEXT` becomes `SHORT_TEXT`; with no `type`, options make a single choice and none a short text; `required`
  defaults to true. A choice question needs at least two options (the builder rule). A body with neither `surveyId`
  nor `questions` is still `400 surveyId is required`.
- `GET /api/campaigns/{id}/results`: each question has `questionType` (exact: `SHORT_TEXT`, `NPS`, ...) and
  `type`, which is `TEXT` for `SHORT_TEXT`, `LONG_TEXT` and `DATE` (the function checks `q.type === 'TEXT'` to list
  `textAnswers`) and the exact type otherwise. New clients should read `questionType`.

## Dropping `questions.campaign_id` later

`questions.campaign_id` still has a foreign key to `legacy_campaigns`; nothing reads it except the repair above.
After the rollback window: find the constraint (`select constraint_name from information_schema.key_column_usage
where table_name = 'questions' and column_name = 'campaign_id'`), then
`ALTER TABLE questions DROP FOREIGN KEY <name>; ALTER TABLE questions DROP COLUMN campaign_id; DROP TABLE legacy_campaigns;`
and delete `LegacyRenameProcessor` and `LegacyCampaignMigration` (they no-op once the table is gone). Rollback to
the old app is not possible after this.

## SURVEY-3 (campaigns, recipient lists, personal links): nothing to run

All schema changes are additive and made by `ddl-auto=update` on start (MySQL) or `create-drop` (H2):

* new tables `campaign_recipients`, `recipient_tokens`, `email_suppressions`, `mail_deliveries`;
* new nullable or defaulted columns: `campaigns` (`invite_*`, `reminder_*`, `thank_you_*`, `open_link_enabled` (column default
  true, so existing rows keep their open link; new campaigns are created with it off), `allow_edit` default false, `carry_attributes` default false), `recipient_list_entries.attributes`,
  `user_responses.recipient_id` and `updated_at`.

Existing campaigns, share links, responses, webhooks and exports behave as before (their open link stays on). The
only visible change in old flows: addresses on the opt-out list are skipped by the old `POST /api/campaigns/{id}/invites`.
Rolling back is safe (old code ignores the new columns and tables); personal links stop working after a rollback.
`MySqlCampaignFlowTest` (Testcontainers; skipped without Docker) and `H2MySqlModeCampaignFlowTest` start the app on the
previous schema with rows in it and check this upgrade.

Running the real-MySQL test: `mvn -f backend/pom.xml test -Dtest=MySqlCampaignFlowTest` on a machine with Docker (it
pulls `mysql:8.4`). Without Docker it is **skipped**, not failed; `.github/workflows/ci.yml` runs it on every pull
request because GitHub's Ubuntu runners have Docker. The H2 `MODE=MySQL` variant always runs.
