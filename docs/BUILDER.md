# Survey builder

`/builder` (admin or creator, signed in with OIDC) is one page to make a survey. `/builder?new` offers a
blank survey or a template (event feedback, product feedback, NPS); `/builder?id=<survey id>` edits one.

![The builder with the Event feedback template: editor on the left, live phone preview on the right](screenshots/builder.png)

| | |
|---|---|
| ![Choose blank or a template](screenshots/builder-templates.png) | ![Live preview, 390 px phone frame](screenshots/builder-preview.png) |
| `/builder?new`: blank survey or a template | The live preview (the page the respondent gets) |
| ![Published survey](screenshots/builder-published.png) | ![The respondent page on a phone](screenshots/respondent-mobile.png) |
| Published: read-only, **Edit as new version** | `/r/<token>` at 390x844, no sign-in |

The images come from `npm run screenshots` in `backend/src/main/web` (Playwright; not run in CI): it creates a
sample survey from the *Event feedback* template ("Annual conference feedback"), publishes it, makes a campaign
and captures the pages. See the header of `screenshots/capture.mjs` for how to start the app (standalone dev
mode) and install the browser. The UI is also tested with vitest/jsdom.

## What you can do on the page

- Title, intro, and questions with an inline **Add question** (pick one of the nine types first). Answers
  to choice questions are options edited in place.
- **Reorder** by dragging the handle (⠿) or with the up/down buttons (keyboard and touch friendly).
- **Required** per question. **Sections** are pages for the respondent.
- **Show-if**: "Show this question only if *Q2* is / is not / is answered". One condition, on an *earlier*
  question; moving or deleting the target clears the rule. (The API also accepts op `in`.)
- **Live preview** on the right: the same renderer as `/r/<token>` (`respondent/render.js`), in a 390 px
  frame, so what you see is what respondents get on a phone.
- Autosave of the draft 0.8 s after the last change. Publish is disabled while anything is invalid; problems
  show next to the field.
- **Duplicate** (a new survey, "(copy)", new qids, same machine names), **Publish**, **Edit as new version**.

## Types

| Type | Respondent sees | Stored |
|---|---|---|
| SINGLE_CHOICE | radio buttons | `selected_option_id` |
| MULTIPLE_CHOICE | checkboxes | one row per option |
| RATING | 1-5 or 1-10 buttons (`config.max`) | `numeric_response` |
| NPS | 0-10 buttons | `numeric_response` |
| SHORT_TEXT / LONG_TEXT | input / textarea (2000 max) | `text_response` |
| YES_NO | two radios | `text_response` "yes" / "no" |
| DATE | date input | `text_response`, ISO `YYYY-MM-DD` |
| OTHER | radios, the last asks for text | option row, `text_response` = the text |

## Versions

Draft → published; a published version never changes. **Edit as new version** copies it into the next draft
keeping every `qid` and machine name. Each response stores the survey version it was answered on; a
campaign stays on its version until you press **Upgrade** (`POST /api/campaigns/{id}/upgrade`).
Renaming the machine name of a question that was ever published is refused (409), because it would split
the export column. New questions in a new version may be named freely.

## Show-if rules

`{qid, op, value}` with op `eq`, `neq`, `in`, `answered`, evaluated on the server (`ShowIfEvaluator`) and in
the browser (`respondent/showif.js`) against the same cases (`backend/src/test/resources/showif-cases.json`).
A hidden question is neither required nor stored; an answer sent for a hidden question is a 400.
For multiple choice `eq` means "contains"; `neq` is true when the question is unanswered.

## Layout of the code

`backend/src/main/resources/builder/` (served by `BuilderController` at `/builder/assets/*`): `builderState.js`
(pure editing rules), `builder.js` (DOM), `dragReorder.js`, `preview.js`, `previewFrame.*`. Tests:
`backend/src/main/web/tests` (`npm test`).
