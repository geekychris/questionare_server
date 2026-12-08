<p align="center">
  <img src="assets/logo.png" alt="Questionare Server logo" width="180">
</p>

# Questionnaire Application

Build a survey on one page, send it to a list of people as a **campaign** with a
share link, and read or export the results.

## Concepts

| | |
|---|---|
| **Survey** | What you ask: title, intro, sections and questions. Versioned: a **draft** is editable; **publishing** makes that version immutable; editing a published survey starts the next draft. (Before SURVEY-2 this was called a "campaign".) |
| **Campaign** | A published survey version sent to a list of people: a share link (`/r/<token>`), dates, optional sign-in, a recipient list, a webhook. Pinned to one version until you `upgrade` it. |
| **Question** | Nine types: single choice, multiple choice, rating (1-5 or 1-10), NPS (0-10), short text, long text, yes/no, date, other (please specify). Required flag, optional **show-if** (one condition on an earlier question) and sections (pages). |
| **qid / machine name** | `qid` never changes; the snake_case machine name is the column name in exports and is fixed once a question has been published. Every response records the survey version. |

The builder is at `/builder` ([docs/BUILDER.md](docs/BUILDER.md)). Exports for a
warehouse, big-data tools and LabelHive: [docs/EXPORT.md](docs/EXPORT.md), with a
working labeling example in [docs/examples/labeling](docs/examples/labeling/README.md). To label answers in LabelHive from the results page and get the labels back (per response and in the warehouse as `response_labels`): [docs/LABELING.md](docs/LABELING.md).
Upgrading an existing database: [docs/MIGRATION.md](docs/MIGRATION.md).

- **Admin UI** (Vaadin, served by the backend at `/`): Surveys, Campaigns and
  Recipient lists, for users with the `admin` or `creator` role, signed in with
  OpenID Connect (CS-279). The survey builder is `/builder`.
- **Respondents** need no account: each campaign has an unguessable share link
  `/r/<token>`; a campaign can optionally require sign-in. See
  [docs/RESPONDENTS.md](docs/RESPONDENTS.md).
- **JSON API** under `/api` for the same operations (session + CSRF token).

The backend (`backend/`) is the whole deployed app: Java 17+, Spring Boot 3.5,
Spring Security OAuth2 client, Spring Data JPA, Vaadin 24.9, MySQL (H2 for
tests and the dev profile). `frontend/` holds an older React/MUI SPA over the
same API; it is **not deployed** and is unmaintained (its "take survey" page
used an endpoint that no longer exists — respondents use `/r/<token>`). Its `react-router-dom` is pinned to v6 because CRA 5 / Jest 27 cannot resolve v7; its smoke test runs in `cloudstack.build.yaml`.

## Authentication

Two ways to sign in, chosen by configuration:

- **OIDC** (set `OIDC_ISSUER`): any standard OpenID Connect provider, authorization
  code + PKCE S256, Spring registration id `oidc`, so the redirect URI to register is
  `https://<app host>/login/oauth2/code/oidc`. The client is built from the provider's
  `/.well-known/openid-configuration` the first time someone signs in, not at startup, so the
  app starts while the provider is down (sign-in answers 503 until it is reachable; retried
  every few seconds).
- **Standalone** (`OIDC_ISSUER` empty): per-user local accounts in the app's database, each
  with its own BCrypt-hashed password. With OIDC set, local accounts are **off** unless
  `LOCAL_LOGIN_ENABLED=true` (then both work and the login page offers both).

| Variable | | |
|---|---|---|
| `OIDC_ISSUER` | empty = standalone | issuer URL; browser-facing endpoints come from discovery, and it is the expected `iss` |
| `OIDC_BACKCHANNEL_URL` | default: the issuer | base for discovery, token and JWKS calls from the server (e.g. an internal or `:8443` address) |
| `OIDC_CLIENT_ID` | required with an issuer | |
| `OIDC_CLIENT_SECRET` / `OIDC_CLIENT_SECRET_FILE` | one required with an issuer | the env value wins; the file is read once at startup |
| `OIDC_SCOPES` | `openid profile email` | space or comma separated; must include `openid` |
| `OIDC_ROLES_CLAIM` | `roles` | the ID-token claim carrying the user's roles (a list, or a space/comma separated string) |
| `OIDC_ROLE_MAP` | empty | `provider-role=admin,other=creator`; empty means the claim already uses `admin`/`creator`/`respondent`. When set it is strict: only the mapped provider roles grant access |
| `LOCAL_LOGIN_ENABLED` | `false` | only matters with an issuer set; with no issuer local accounts are always on |
| `LOCAL_ADMIN_USERNAME` | `admin` | the first local account, created only while no account exists |
| `LOCAL_ADMIN_PASSWORD` / `LOCAL_ADMIN_PASSWORD_FILE` | random, logged once | that account's password (at least 12 characters); not shared with anyone else |
| `APP_PUBLIC_URL` | optional | base of the share links, e.g. `https://survey.example.com` (else relative) |
| `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USERNAME`, `DB_PASSWORD` | `DB_PASSWORD` required | MySQL |
| `APP_CORS_ORIGINS` | optional | exact origins allowed to call `/api` cross-origin (SPA development only; default none) |

The app refuses to start with an issuer but no client id or secret, or with a bad
`OIDC_SCOPES` / `OIDC_ROLE_MAP`.

> **Deployments:** set `LOCAL_ADMIN_PASSWORD` (or `_FILE`). When it is unset the generated one-time password is written to the application log in plaintext (WARN), so anyone who can read the logs sees it; change it right away with `POST /api/me/password`.

**Local accounts.** The first admin is created at startup when the `local_accounts` table is
empty. After signing in, an admin creates the others, each with their own password (12+
characters, not the username; usernames are case-insensitive):

```bash
# sign in at /login in a browser, or script it with a session cookie and the CSRF token (GET /api/csrf)
POST /api/local-accounts            {"username":"carol","password":"a long passphrase","roles":["creator"]}
GET  /api/local-accounts            list
PUT  /api/local-accounts/{id}       {"roles":["admin"],"enabled":true}   (the last enabled admin cannot be disabled or demoted)
POST /api/local-accounts/{id}/password   {"password":"..."}               admin reset
POST /api/me/password               {"currentPassword":"...","newPassword":"..."}   any local user
```

**Profiles and logging.** The first sign-in of a person (OIDC `sub` or `local:<id>`) creates a
row in `user_profiles` (username, email when the provider sends one); later sign-ins refresh it.
Every sign-in, refusal and failed local login is one INFO line on logger
`com.example.questionnaire.signin`, e.g. `sign-in ok sub=… username=… method=oidc`,
`sign-in refused sub=… username=… reason=no_role`. Tokens, passwords and secrets are never logged.

Behind the proxy: `server.forward-headers-strategy=framework`, so redirect URIs
use the public name from `X-Forwarded-Host`/`-Proto`. When the request came in
on an explicit non-443 https port (e.g. `survey.example.com:8443`), the authorization
and end-session URLs get the same port. Sign-out is local plus RP-initiated logout
(the provider's discovered `end_session_endpoint`, back to `{baseUrl}/`).
Identity headers set by a proxy are ignored.

**Roles** (the roles claim, mapped as above; unknown names ignored):

| Role | Can |
|---|---|
| `admin` | everything: all campaigns, delete, results, `/api/responses`, local accounts |
| `creator` | create campaigns; edit, close/reopen, rotate the link of and read results of **their own** campaigns (no delete) |
| `respondent` | only answer campaigns that require sign-in |

A sign-in with none of these roles is refused (403 page) and creates no profile.

**Endpoint rules:** `/actuator/health` (and `/readiness`, `/liveness`) public;
`/r/**` public, with the controller enforcing token state and `requireLogin`;
`/api/me`, `/api/csrf` any signed-in user; `DELETE /api/campaigns/*` and
`/api/responses/**` admin; other `/api/**` and the admin UI admin or creator;
everything else needs a session. Browsers without a session are redirected to
`/oauth2/authorization/oidc` (or `/login` when local accounts are on); `/api/**` answers 401.

**CSRF** is on. Vaadin handles its own; JSON clients get the token from
`GET /api/csrf` (`{headerName, token}`) and send it as `X-CSRF-TOKEN`. The
respondent submit is exempt and uses a JSON-content-type + custom-header check
instead (docs/RESPONDENTS.md).

## API (signed in, or with an API token)

```
GET    /api/me                               {username, roles}
GET    /api/csrf                             {headerName, token}
GET    /api/surveys                          admin: all; creator: own
POST   /api/surveys                          {title, template?: event_feedback|product_feedback|nps|conference_session_feedback} -> draft
GET    /api/surveys/templates                [{name, title, questions}]
GET    /api/surveys/{id}[?version=n]         the draft if there is one, else the latest version
PUT    /api/surveys/{id}/draft               replace the draft (400 {errors:[{path,message}]}; 409 once published)
POST   /api/surveys/{id}/publish             the draft becomes immutable
POST   /api/surveys/{id}/versions            start the next draft from the latest published version
POST   /api/surveys/{id}/duplicate           a new survey ("(copy)"), new qids, same machine names
GET    /api/surveys/{id}/schema              column dictionary + JSON Schema of the exports
GET    /api/campaigns                        admin: all; creator: own
POST   /api/campaigns                        {surveyId, name?, versionNo?, startDate?, endDate?, requireLogin?, recipientListId?, webhookUrl?}
                                             legacy (cloud-stack functions): {title, questions[], ...} with no surveyId creates + publishes a survey, then the campaign (docs/MIGRATION.md)
GET    /api/campaigns/{id}
PUT    /api/campaigns/{id}                   name, dates, flags, webhook, recipient list
POST   /api/campaigns/{id}/upgrade           move to the latest published version of the survey
DELETE /api/campaigns/{id}                   admin
GET    /api/campaigns/{id}/share             {token, url, open, requireLogin}
POST   /api/campaigns/{id}/share/rotate|close|open
GET    /api/campaigns/{id}/results           per machine name: counts per option, averages, free text
GET    /api/campaigns/{id}/export            format=csv|jsonl|labelhive, shape=wide|long, after=, limit=, field=  (docs/EXPORT.md)
GET    /api/campaigns/{id}/download          format=csv|parquet, shape=wide|long: the whole campaign as one file (docs/EXPORT.md)
GET    /api/admin/events/status              admin: outbox counts (POST .../backfill, .../requeue; docs/WAREHOUSE.md)
GET    /api/admin/contract                   admin: the response data contract (POST .../publish sends it to Data Steward)
GET    /api/mail/status                      {enabled} (public: only says whether mail is configured)
POST   /api/campaigns/{id}/invites           {to?: [addresses] or "a@x, b@y", listIds?: [ids], note?} -> {results:[{to, sent, error}], sent, notSent}; with no addresses the campaign's recipient list
GET    /api/recipient-lists                  [{id, name, ownerName, size, updatedAt}]  admin: all; creator: own
POST   /api/recipient-lists                  {name, members?} -> {id, name, ownerName, members:[{email, name}], createdAt, updatedAt}
GET    /api/recipient-lists/{id}
PUT    /api/recipient-lists/{id}             {name?, members?}  rename and/or replace the members
DELETE /api/recipient-lists/{id}
POST   /api/recipient-lists/{id}/members     {members}  add
DELETE /api/recipient-lists/{id}/members     {members}  remove (by address, ignoring case)
```

The full contract is `backend/openapi.yaml`. **Breaking change (SURVEY-2):** `/api/campaigns`
used to be the survey definition (with `questions`); that is now `/api/surveys`, and
`/api/questions`, `/api/answer-options` and `/api/campaigns/{id}/questions` are gone.

Members are strings (`"sam@example.com"` or `"Sam Lee <sam@example.com>"`) or
objects `{email, name}`.

Campaign JSON includes `surveyId`, `surveyVersion`, `shareToken`, `shareUrl`,
`acceptingResponses`, `ownerName` and `responseCount`. Respondent endpoints: docs/RESPONDENTS.md.

### API tokens

For programs (the site's FaaS functions, scripts), `API_TOKENS` holds
`label=token` pairs separated by commas (each token at least 24 characters;
empty = off). A request to `/api/**` with `Authorization: Bearer <token>` acts
as the service principal `api:<label>` with the **creator** role: it owns the
campaigns and lists it creates (admins see them too), cannot delete campaigns
or read `/api/responses`, and never reaches the admin UI. Nothing is kept in a
session, and only requests a token actually authenticated skip the CSRF check;
a missing or unknown token is handled exactly as before (401 or CSRF 403).
Only SHA-256 hashes of the tokens are kept in memory, compared in constant
time. An invite sent with a token may set `from`, the inviter's name in the
email (people signing in are always named as themselves).

The cloud-stack deploy generates one token per site (label `faas`) and gives
it to the site's FaaS server as the `survey` connection.

## Recipient lists

**Recipient lists** (header link) are named address lists, owned like
campaigns: a creator sees and edits their own, an admin all. Create one by pasting or uploading CSV
(`name,email` plus attribute columns such as `company`, `role`, `segment`) and edit it in a table, or paste one address
per line (`name@example.com` or `Sam Lee <sam@example.com>`). Addresses are
checked, duplicates dropped ignoring case, at most 1,000 a list, and names are
unique per owner. Lists are reusable across campaigns and an address that opted out
is skipped everywhere. API: `POST /api/recipient-lists/import?name=...` (CSV body),
`GET /api/recipient-lists/{id}/export.csv`. Pick lists in a campaign's "Email the link" dialog, or send
`listIds` to the invite API: the addresses of all lists and `to` are merged and
each gets one email (the per-request limit below applies to the merged total).

## Campaigns: personal links, reminders, tracking

A campaign is a published survey version sent to a list: **Campaigns → Send & track** adds the people, sends
each of them an invite with their own no-account link (`/r/k/<token>`, 128 random bits, stored hashed), reminds
non-responders after the days you choose, shows the thank-you page you wrote, and tracks sent / started / answered
and a delivery log. The anonymous `/r/<token>` link stays as an optional, rate-limited open link. Responses carry
a pseudonym, and optionally the recipient's list attributes, into the warehouse and LabelHive feeds.
See [docs/CAMPAIGNS.md](docs/CAMPAIGNS.md), [docs/RESPONDENTS.md](docs/RESPONDENTS.md) and
[docs/EXPORT.md](docs/EXPORT.md).

## Emailing invites

On the campaign list, the envelope next to an open campaign's share link emails
that link to the addresses you paste (one per line or comma separated), each
person in their own message, with an optional note. The result for every
address is shown; the ones that didn't go stay in the box. The button only
appears when mail is configured.

Only an admin, or the creator who owns the campaign, can send. The message is
fixed text (who invites, the title, the note, the link, when it closes); the
title is reduced to one line for the subject, and the app logs the recipient,
never the link. Limits: 50 addresses a request, 50 emails an hour, 3 to one
address an hour (in memory, per instance).

| Setting (env) | Default | |
|---|---|---|
| `QUESTIONNAIRE_MAIL_HOST` | empty (mail off) | e.g. `smtp-relay.gmail.com` |
| `QUESTIONNAIRE_MAIL_PORT` | from TLS (587 / 465 / 25) | |
| `QUESTIONNAIRE_MAIL_TLS` | `starttls` | STARTTLS required and the certificate checked; `tls`; `none` only for a test catcher without an account |
| `QUESTIONNAIRE_MAIL_USERNAME` | empty (no sign-in) | a relay that accepts the site's address needs none |
| `QUESTIONNAIRE_MAIL_FROM` | the account | |
| `QUESTIONNAIRE_MAIL_FROM_NAME` | `Surveys` | |
| `QUESTIONNAIRE_MAIL_REPLY_TO` | empty | |
| `QUESTIONNAIRE_MAIL_PASSWORD_FILE` | `/var/run/questionnaire/smtp/password` | read for each send, only with an account |

## Webhooks

A campaign can notify another system when someone answers: give it a **webhook URL** and each
response is POSTed there as signed JSON (for example to a FaaS function's route, which can then
email, file a ticket, or update a sheet). It is optional and per campaign.

**Setting it.** The owner or an admin, in the campaign editor's **Webhook** section (with
**Send test** and the recent deliveries), or through the API:

| | |
|---|---|
| `GET /api/campaigns/{id}/webhook` | `{enabled, allowedHosts, url, events, knownEvents, deliveries}` (last 20) |
| `PUT /api/campaigns/{id}/webhook` | `{"url": "...", "events": ["response.created", "campaign.closed"]}`; `url` `""` removes it |
| `POST /api/campaigns/{id}/webhook/test` | queue a `ping` delivery |
| `POST /api/campaigns` / `PUT /api/campaigns/{id}` | also take `webhookUrl` and `webhookEvents` (on update, a missing `webhookUrl` leaves it alone) |

Events: `response.created` (default) and `campaign.closed` (the survey stops accepting responses);
`ping` comes only from **Send test**.

**What is sent.** `POST <url>` with `Content-Type: application/json` and:

| header | |
|---|---|
| `X-Questionnaire-Event` | the event |
| `X-Questionnaire-Delivery` | a UUID per delivery (the same on every retry) |
| `Idempotency-Key` | the same UUID, so a FaaS route runs a retried delivery once |
| `X-Questionnaire-Signature` | `sha256=<hex HMAC-SHA256 of the raw body>` with the site's `WEBHOOK_SECRET` |

```json
{"event": "response.created", "deliveryId": "6f1c…",
 "campaign": {"id": 6, "title": "FaaS survey test", "link": "https://survey.example.com/r/…"},
 "response": {"id": 41, "submittedAt": "2026-11-24T22:10:03Z",
   "respondent": null,
   "answers": [{"questionId": 12, "question": "Did this arrive?", "type": "choice", "value": "Yes", "optionId": 30},
               {"questionId": 13, "question": "Comments", "type": "text", "value": "…"}]}}
```

`respondent` is `{name, email}` only when the campaign requires sign-in; anonymous responses
stay anonymous. `campaign.closed` and `ping` carry `event`, `deliveryId` and `campaign` (ping adds
`message`).

**Delivery.** Responses are queued after they are stored and sent by a background thread every
couple of seconds, so a respondent is never slowed or failed by a webhook. A 2xx is success;
anything else (or no answer within 10 s) is retried after 10 s, 1 min, 5 min and 30 min, then
marked failed (5 tries, `app.webhooks.max-attempts`). Redirects are not followed. Every delivery
is recorded (status, tries, last HTTP code and error) and shown on the campaign page. The queue is
in the database, so restarts don't lose deliveries; it assumes one replica.

**Verifying.** Compute HMAC-SHA256 of the exact body bytes with the shared secret, hex-encode,
prefix `sha256=`, and compare in constant time with `X-Questionnaire-Signature`. A FaaS
http trigger does this itself when its config has `"verify": "<webhook connection>"` (faas
`docs/CONNECTORS.md`, "webhook"). Signatures carry no timestamp, so dedupe on the delivery id if
replays matter.

**Site settings (off unless both are set):**

| Variable | |
|---|---|
| `WEBHOOK_ALLOWED_HOSTS` | hosts a webhook may name, comma-separated: exact (`192.168.1.177`) or a leading-dot suffix (`.example.com`, subdomains only) |
| `WEBHOOK_SECRET` | the HMAC key |

The allowlist is the guard against a creator pointing the server at internal addresses: only the
URL's host name is checked, not what it resolves to, so list names you control (or IPs).

## Responses into the warehouse

Each response can be published as a CloudEvent (`survey.response.submitted`, through an outbox so nothing is lost while the bus is
down) and loaded into Iceberg tables that Trino queries (`surveys`, `questions`, `campaigns`, `recipients`, `responses`,
`answers`), with a published data contract and a CSV/Parquet download per campaign. All of it is off unless configured:

| variable | meaning |
|---|---|
| `EVENTS_ENABLED`, `EVENTS_URL`, `EVENTS_TOKEN_FILE`, `EVENTS_KAFKA_BOOTSTRAP`, `EVENTS_KAFKA_TOPIC`, `EVENTS_MAX_ATTEMPTS`, `EVENTS_RETENTION_DAYS`, `EVENTS_DATASCHEMA` | response events and where they go |
| `WAREHOUSE_PSEUDONYM_SALT` / `WAREHOUSE_PSEUDONYM_SALT_FILE` | **required** with events or the sink; never change it |
| `WAREHOUSE_TRINO_URL`, `WAREHOUSE_TRINO_USER`, `WAREHOUSE_TRINO_PASSWORD_FILE`, `WAREHOUSE_CATALOG`, `WAREHOUSE_SCHEMA`, `WAREHOUSE_POLL_MILLIS` | the sink (empty URL = off) |
| `DATASTEWARD_URL`, `DATASTEWARD_TOKEN_FILE`, `DATASTEWARD_PROJECT` | publishing the data contract (optional) |

Details, the event, the tables, example queries and a local Nessie + MinIO + Trino stack: [docs/WAREHOUSE.md](docs/WAREHOUSE.md).

A complete, runnable example (survey, campaign to 200 people, responses, warehouse, LabelHive labels): [docs/EXAMPLE.md](docs/EXAMPLE.md), `examples/event-feedback/run.sh all`.

## Local development

Without MySQL or an OIDC provider, use the `dev` profile (H2 in memory). With
`OIDC_ISSUER` empty that is standalone mode: sign in as the bootstrap admin.

```bash
cd backend
SPRING_PROFILES_ACTIVE=dev LOCAL_ADMIN_PASSWORD='<12+ characters>' ./mvnw spring-boot:run
# without LOCAL_ADMIN_PASSWORD a random one-time password is logged at startup
```

Open http://localhost:8080/ and sign in as `admin`. The same standalone mode works against
MySQL without the `dev` profile; keep `OIDC_ISSUER` empty.

Against a real provider: set the variables above (and a MySQL), e.g. with
docker compose: copy `.env.example` to `.env` (gitignored), fill it in, then
`docker compose up --build`. The provider must have
`http://localhost:18007/login/oauth2/code/oidc` as a redirect URI.

## Tests and builds

```bash
cd backend
./mvnw test                                  # H2, a stub discovery endpoint (no external network)
cd src/main/web && npm ci && npm test        # vitest: builder state and UI, show-if, respondent renderer
./mvnw -Pwarehouse-it -Dtest=TrinoWarehouseIT verify               # + the Trino integration test; needs scripts/warehouse-stack.sh up wait
./mvnw -Pproduction -DskipTests package      # jar with the Vaadin production bundle (fetches Node)
```

Vaadin is pinned to 24.9.18: later Vaadin 24 patches need a commercial license
to build in production mode. The free path forward is Vaadin 25 with Spring Boot 4.

## Deployment

In Chris's lab the app is deployed by cloud-stack (`deploy/questionnaire/`),
which builds from `main`, runs MySQL, registers the OIDC client and creates the
Secrets. `k8s/` and `docker-compose.yml` here are generic examples; neither
contains credentials (Secrets / `.env`).

## License

This project is licensed under the MIT License - see the LICENSE file for details.
