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
   - question types as stored: `MULTIPLE_CHOICE` stays `MULTIPLE_CHOICE` (now shown as **checkboxes**; old
     answers keep one row per chosen option), `TEXT` becomes a text question, an unset type becomes a single choice
     when it has options and short text otherwise; machine names are generated from the question text
     (`comments`, `comments_2`).

`legacy_campaigns` is **kept** for rollback. To roll back: stop, deploy the old version, `DROP` the new tables
and `ALTER TABLE legacy_campaigns RENAME TO campaigns` (and delete the marker).

## Breaking API change

`/api/campaigns` (with `questions`) is now `/api/surveys`; `/api/campaigns` is the new meaning.
`/api/questions`, `/api/answer-options`, `/api/user-responses`, `PUT /api/campaigns/{id}/questions` are removed.
The webhook payload gained `schemaVersion: 2` (additive).
