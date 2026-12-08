# Campaigns: send a survey to a list of people (SURVEY-3)

Words: a **Survey** is the definition (questions, versions; see [BUILDER.md](BUILDER.md)). A **Campaign** is one
published survey version sent to people: a recipient list, an open and close window, the messages, and the links.
Authors sign in (OIDC, CS-279). **Respondents never sign in**: they open a link.

```
Survey ──publish──▶ version ──▶ Campaign ◀── Recipient list(s)
                                   │  invite / reminders / thank-you
                                   ▼
        personal link  /r/k/<token>   one per person, bound to that person's response
        open link      /r/<token>     optional, anonymous, rate-limited
```

## Walkthrough (UI)

1. **Recipient lists** (header link) → *New list*. Paste CSV or upload a file; *Preview and load into the table*
   shows how many rows were read, which duplicates were dropped and which lines are wrong. Edit names, emails and
   attributes in the table (an *opted out* badge marks addresses on the opt-out list), then *Save*.
   CSV: header row `name,email` plus any further columns (`company`, `role`, `segment`, ...) which become
   attributes. Quoted commas and line breaks, a UTF-8 BOM and CR/LF/LF line ends work. Addresses are de-duplicated
   ignoring case (first row wins). Up to 1,000 addresses, 20 attributes (names `[a-z0-9_]`, up to 40 characters),
   values up to 200 characters. Lists are reusable across campaigns.
2. **Surveys** → build and publish ([BUILDER.md](BUILDER.md)). **Campaigns** → *New campaign* (pick the published survey).
3. **Campaigns → Send & track**:
   * *Messages*: invite subject and body, reminder subject and body, reminder days (e.g. `3, 7` = to people who have
     not answered 3 and 7 days after their invite), the thank-you title and text, and the options below. A preview
     shows the invite with sample values.
   * *People & sending*: pick lists → *Add people from these lists* (a snapshot per campaign; later list edits do not
     change a running campaign, and nobody who answered is ever removed) → *Send invites*. *Send reminder now*
     queues a reminder for everyone invited who has not answered. *Download personal links (CSV)* gives
     `name,email,link` for sending from your own mailer (fresh tokens each time; earlier ones keep working).
   * *Tracking & delivery log*: counts (people, invited, started, answered, opted out, failed, response rate) and
     one log row per email (status, tries, a sanitised error; never a link).
4. Results show the response rate; exports and the LabelHive file feed are in [EXPORT.md](EXPORT.md); labelling answers in LabelHive and getting the labels back is [LABELING.md](LABELING.md).

Options per campaign:

| Option | Default | |
|---|---|---|
| Anonymous open link (`openLinkEnabled`) | off for new campaigns; on for campaigns that existed before SURVEY-3 | when off, `/r/<token>` answers 404 as if unknown; personal links keep working |
| Change answers until close (`allowEdit`) | off | the personal link can be used again; the answers are replaced, the `submission_id` stays |
| Carry attributes (`carryAttributes`) | off | list attributes appear as `attr_<key>` columns and `data.attributes` in the exports |

## Messages

Plain text only. Placeholders (anything else is refused when you save):

| | |
|---|---|
| `{{name}}` | the person's name (or "there") |
| `{{link}}` | their personal link (required in invite and reminder bodies) |
| `{{survey}}` | the survey title |
| `{{close_date}}` | when the campaign closes |
| `{{unsubscribe_link}}` | the one-click opt-out page; **appended automatically when your text has none** |

Values are made safe before they go in: control characters (CR/LF) become spaces so a name can't add a header or a
line to a subject, long values are cut at 120 characters, and HTML stays plain text. Defaults are used when a text is
empty. API: `PUT /api/campaigns/{id}/messages` (see `backend/openapi.yaml`); `null` = unchanged, `""` = default.

## Sending

`POST /api/campaigns/{id}/send {"kind":"invite"|"reminder"}` queues one row per person in `mail_deliveries`
and returns 202. A background worker (every 5 s) sends them through the site's mail settings (the same
`QUESTIONNAIRE_MAIL_*` as before; in the lab: Mailpit with `QUESTIONNAIRE_MAIL_TLS=none`):

* throttled to `QUESTIONNAIRE_MAIL_THROTTLE_PER_MINUTE` (30) messages a minute, on top of the hourly limits of the mail
  service (a "too many this hour" answer re-queues the row without using an attempt);
* transient failures are retried after 1, 5 and 30 minutes, then the row is `FAILED` (4 attempts); an invalid
  address or a permanent SMTP rejection (5xx) fails at once and marks the person `BOUNCED`. `BOUNCED` only
  catches what the SMTP server says while we hand the message over (a synchronous 5xx); asynchronous bounces and
  delivery reports that arrive later as mail are not read, so an address can be `SENT` and still never arrive;
* before each send it re-checks that the campaign is still open and the address not opted out (`SKIPPED`,
  `SKIPPED_OPTOUT`);
* each message gets **fresh** tokens (a reminder never breaks the link in the invite), a `List-Unsubscribe` and
  `List-Unsubscribe-Post: List-Unsubscribe=One-Click` header.

Reminders: hourly, for each open campaign with reminder days, every person who was invited, has not answered, is
not opted out and whose next offset is due gets one reminder (never twice for one offset, none after the campaign
closes). `QUESTIONNAIRE_MAIL_WORKER_ENABLED=false` switches both timers off (tests drive them directly).

## Opting out

`GET /r/u/<token>` shows a confirm page and changes nothing (mail scanners open links); `POST` records the address
in `email_suppressions`. It is **global**: every campaign, list and owner honours it (sync marks the person
`OPTED_OUT`, the worker skips, the old `POST /api/campaigns/{id}/invites` reports "opted out" per address). Any
creator can add an address (`POST /api/suppressions`); only an admin can list or remove entries.

## Sizes and limits

1,000 addresses per list; 5 reminder offsets (1 to 60 days); drafts 64 KiB; the CSV body 2 MB.
