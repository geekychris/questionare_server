# Respondents and share links

Two kinds of link, both without an account (SURVEY-3, [CAMPAIGNS.md](CAMPAIGNS.md)):
the **personal link** `/r/k/<token>`, one per recipient, which binds the answer to that person, and the optional
**anonymous open link** `/r/<token>` described first below.

People answering a survey need no account. (Since SURVEY-2 a *campaign* is a published survey version sent to people; the link below belongs to the campaign. Questions are the nine types of docs/BUILDER.md, pages, show-if and required flags are handled in the browser and checked again on the server; a hidden question is neither required nor stored.) Each campaign has a **share link**:

    https://survey.<zone>/r/<token>

`<token>` is 128 random bits from `SecureRandom`, base64url without padding
(22 characters, `[A-Za-z0-9_-]`). It is generated when the campaign is
created (campaigns that predate share links get one at startup) and is the
only thing that identifies the campaign to a respondent: campaign ids,
owners, results and other campaigns are never exposed under `/r/`.

## Why everything is under `/r/`

The cloud-stack proxy puts the app behind sign-in (`exposure: login`) and
serves only the path prefix `/r/` without it (`publicPaths: [/r/]`). So the
whole respondent surface lives there:

| Path | |
|---|---|
| `GET /r/{token}` | the survey page (server-rendered HTML shell; strict CSP, `no-store`) |
| `GET /r/assets/respond.js`, `/r/assets/respond.css` | the page's script and stylesheet (plain DOM, no libraries) |
| `GET /r/{token}/form` | the questions, JSON: `{title, description, requireLogin, questions:[{id, text, type: "CHOICE"\|"TEXT", required, options:[{id, text}]}]}` |
| `POST /r/{token}/responses` | submit, JSON `{answers:[{questionId, optionId}\|{questionId, text}]}` with headers `Content-Type: application/json` and `X-Respondent: 1`; 201 `{status:"recorded"}` |

Answers: | status | meaning |
|---|---|
| 404 | unknown (or rotated-away) token |
| 410 | the campaign is closed (closed by its owner, or outside its start/end dates) |
| 401 / login redirect | the campaign requires sign-in and there is no session |
| 400 | invalid answers (unknown question or option, missing required answer, text over 2000 characters, malformed JSON) |
| 409 | already answered (see below) |
| 413 | body over 64 KiB |
| 403 / 415 | missing `X-Respondent: 1` header / not JSON |

Only plain paths are used (the proxy ignores `publicPaths` for paths with
`..`, `//` or percent-encoding), which is why the token is base64url.

## Owner controls (admin UI and API)

The campaign list in the admin UI shows each link with **copy** and
**rotate** buttons and a **Close / Reopen** action. The same through the API
(admin or the campaign's creator; CSRF token required, see the README):

| | |
|---|---|
| `GET /api/campaigns/{id}/share` | `{token, url, open, requireLogin}` |
| `POST /api/campaigns/{id}/share/rotate` | new token; the old link answers 404 from now on |
| `POST /api/campaigns/{id}/share/close` | stop accepting answers (the link answers 410) |
| `POST /api/campaigns/{id}/share/open` | accept answers again |

"Open" is the campaign's `active` flag plus its optional start/end dates.
`url` is `APP_PUBLIC_URL + /r/<token>` (relative when `APP_PUBLIC_URL` is unset).

## `requireLogin`

Per campaign, default off. When on, `/r/<token>` needs an OIDC session with
any questionnaire role (`admin`, `creator` or `respondent`): the page
redirects to the sign-in and comes back to the link; the JSON calls answer
401. The answers are stored under the user's OIDC subject (`user:<sub>`) and
each user can answer once. The `respondent` role exists for exactly this: it
grants nothing else (no admin UI, no API).

For campaigns without `requireLogin`, nothing about the respondent is stored:
each submission gets a random id (`anon:<uuid>`), even if the person happens
to be signed in.

## Abuse limits (deliberately minimal)

- Closed or expired campaigns refuse submissions (410); questions lock once
  the first answer arrives, so answers always match the questions.
- Bodies over 64 KiB, more answers than questions, repeated questions,
  options of other questions and text over 2000 characters are refused.
- One response per browser: after a submission an HttpOnly cookie `qr_done`,
  scoped to `/r/<token>`, makes the next submission from that browser 409.
  It is a courtesy against double submissions, not a guarantee (a private
  window gets around it); campaigns that need one-answer-per-person should
  use `requireLogin`.
- CSRF: the submit endpoint is exempt from Spring's CSRF token (anonymous
  pages carry no session) and instead requires `Content-Type:
  application/json` and the custom `X-Respondent` header. A cross-site page
  can send neither without a CORS preflight, and the app allows no CORS on
  `/r/`. This matters for `requireLogin` campaigns, where a forged request
  would otherwise answer in the user's name.
- Rate limits are in the app now (below); they are in memory, per instance, so the proxy is still the place
  for limits that must hold across replicas.

## Anonymous open link: switch, limits, bot check

`openLinkEnabled` (campaign option) switches `/r/<token>` on. It is **off for new campaigns**, so a campaign means
one submission per personal link; switch it on per campaign (Launch dialog or `"openLinkEnabled": true`) when you want
an anonymous link. It stays **on** for campaigns that existed before SURVEY-3 and for those created through the old
`POST /api/campaigns` body with `title` and `questions` (they relied on the share link). When off, page, form and
submit answer 404 as if the token were unknown. Personal links are not affected.

Per client address and campaign (kept only as a hash in memory). The address is the **connection's**. A forwarded
header is read only when the connection comes from a **trusted proxy**:

* `RESPONDENT_CLIENT_IP_HEADER` names the header (`X-Forwarded-For` or `X-Real-IP`);
* `RESPONDENT_TRUSTED_PROXIES` lists the proxies, comma-separated addresses or CIDRs (`10.0.0.0/8,192.0.2.1`; IPv4
  and IPv6, no host names). Empty (the default) means the header is never used.

From any other peer the header is ignored, so a client cannot choose its own address by sending it. With a hop list
(`X-Forwarded-For: a, b, c`) the rightmost entry that is not itself a trusted proxy is the client; earlier entries are
whatever the client sent and are not used. A malformed header falls back to the peer's address. Spring's
`ForwardedHeaderFilter` (`forward-headers-strategy: framework`) rewrites `getRemoteAddr()` from `X-Forwarded-For` for
every peer, so the app captures the real peer first (`ClientAddressCapture`) and the limiter uses that. Without a
trusted proxy configured, everyone behind your proxy shares the proxy's budget: set both variables in a proxied
deployment.

| Limit | Default | Answer |
|---|---|---|
| submits | 10 an hour (`RESPONDENT_SUBMITS_PER_HOUR`) | `429` with `Retry-After` |
| page and form loads | 60 a minute (`RESPONDENT_LOADS_PER_MINUTE`) | `429` with `Retry-After` |

Bot check (`RESPONDENT_BOT_CHECK`, default on; no third party, so the page's CSP stays `default-src 'none'`):
`/form` returns a `stamp` (HMAC-SHA256 over the campaign, the issue time and a random nonce, key `RESPONDENT_SECRET` or random per
start). A submit must echo it, arrive at least `RESPONDENT_MIN_FILL_SECONDS` (3) and at most
`RESPONDENT_STAMP_MAX_AGE_SECONDS` (default 3600) later, and leave the hidden field `website` empty. A stamp is
**single-use**: after an accepted submit it is remembered (in memory, swept once it would have expired anyway, at
most 100000 kept) and refused again; a rejected attempt does not use it up. To submit again, reload the form for a new
stamp. Like the rate limits, the used-stamp set is per instance. Any failure is a `400` with the same message as other rejected answers, so
a bot learns nothing about which check failed. The check sits behind `BotCheck`, which a CAPTCHA can replace.

## Personal link `/r/k/<token>`

The token is 128 random bits (22 base64url characters), made per message, and **stored only as a SHA-256 hash**
(`recipient_tokens.token_hash`): a database leak does not give out working links. A recipient has several live
tokens (invite, reminders, downloaded files), all for the same person. The raw token is in the email or the downloaded
CSV and nowhere else; it is never logged. Pages carry `Cache-Control: no-store`, `Referrer-Policy: no-referrer` and
the strict CSP.

| Path | |
|---|---|
| `GET /r/k/{token}` | the survey page |
| `GET /r/k/{token}/form` | the form plus `resume: {submitted, allowEdit, closesAt, answers}` (the saved draft, or the earlier answers when edits are allowed) and `thankYou: {title, body}` |
| `PUT /r/k/{token}/draft` | save partial answers (`{answers}`, headers as for submit, up to 64 KiB); the page does it a moment after each change |
| `POST /r/k/{token}/responses` | submit; `201`; with `allowEdit` a second submit is `200` `{status:"updated"}` and replaces the rows |
| `GET /r/k/{token}/thanks` | the campaign's thank-you title and text, as data (the page inserts it as text) |

Rules: unknown or malformed token `404` (counted per address: 30 wrong tokens a minute then `429`, so tokens
can't be guessed), campaign closed or not yet open `410` (expiry is the campaign's end date), already answered and
edits not allowed `409`. The answers are stored with `user_id = rcpt:<recipient id>` and a `recipient_id`; exports
show a pseudonym `r-<id>`, **never** the email or name. The webhook `response.created` fires on the first submit only.
A token of campaign A cannot open campaign B or another person's draft.

## Unsubscribe `/r/u/<token>`

See [CAMPAIGNS.md](CAMPAIGNS.md#opting-out). `GET` changes nothing; `POST` records the opt-out (also the RFC 8058
one-click post), idempotent, 404 for a wrong token.

## Legacy email invites (`POST /api/campaigns/{id}/invites`)

The older "email the share link" route is unchanged except that opted-out addresses are skipped and reported per
address. Those emails carry the plain open link, so they have **no** personal unsubscribe link and no
`List-Unsubscribe` headers; the opt-out list is only consulted. Use Send & track (personal links) for mailings where
people should be able to unsubscribe from the message itself.

## Personal data

Recipient lists, campaign recipients (email, name, attributes), drafts and the delivery log are personal data:
only the campaign's owner and admins can read them (anyone else: 404, anonymous: 401), they are never in an export,
a webhook payload or a log line, and the delivery log keeps a sanitised error text, never a link. Deleting a
campaign deletes its recipients, tokens and deliveries; the opt-out list is kept (that is its purpose).
