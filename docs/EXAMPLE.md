# Worked example: event feedback → campaign → responses → warehouse → LabelHive labels (SURVEY-6)

One command runs the whole path on synthetic data (nobody here is real; every address is `@example.com`):

```
survey 'Conference session feedback'  ─publish─▶  campaign to 200 people  ─200 personal links─▶  200 answers (no account)
      │                                                                                              │
      │                                                          event outbox ─▶ warehouse sink ─▶ Trino: responses, answers
      │                                                                                              │
      └─ export?format=labelhive (400 free-text answers) ─▶ LabelHive: sentiment job + topic job ─▶ labels ─▶ Trino: labels
```

Words, as everywhere in this app: a **Survey** is the definition, a **Campaign** is a survey sent to a list of people. Authors
sign in with the cloud-stack OIDC provider (CS-279); **respondents never sign in**, they open their personal link. The example
drives the services over HTTP with an API token instead of a browser session, so it needs no identity provider.

Everything is in [`examples/event-feedback/`](../examples/event-feedback/):

| file | |
|---|---|
| `survey.json` | the survey: session (choice), rating (1-5), NPS, "What did you like?", "What should improve?", topics (multiple choice). The same document is the built-in template **Conference session feedback** (`conference_session_feedback`), so it is also in the builder's template list; a test keeps the two identical |
| `recipients.csv` | 200 invented people: `name,email,segment,role` (segments attendee, speaker, sponsor, student) |
| `responses.jsonl`, `responses.csv` | 200 responses, row *i* is what person *i* answers. Free text is clearly positive, negative, mixed or off-topic, and names topics. `.jsonl` also holds the true labels under `_truth` (never sent to the survey service); `.csv` is the same answers for a spreadsheet |
| `gold.csv` | 40 hand-checked labels (10 per sentiment class, every topic at least twice) |
| `generate.py` | writes the four files above from the seed `20261206`; `--check` fails when a checked-in file differs |
| `load.py` | the loader: steps 1-8 below |
| `queries.sql`, `run_queries.py` | notebook-style Trino SQL (NPS by segment, sentiment by session, top improvement topics) and a runner |
| `run.sh`, `docker-compose.yml` | the local stack and the one-command wrapper |
| `test_generate.py`, `test_load.py` | Docker-free tests; `backend/.../EventFeedbackExampleTest.java` is the Java side |

## Run it

You need Docker with Compose 2.24 or newer, Python 3.9+ (standard library only), and a checkout of the
[labelhive](https://github.com/geekychris/labelhive) repository next to this one (or `LABELHIVE_DIR=/path/to/labelhive`).

```bash
examples/event-feedback/run.sh all      # up (builds both apps, a few minutes), then load --assert
examples/event-feedback/run.sh down     # stop it, delete data and secrets
```

`run.sh up` generates random secrets into `examples/event-feedback/out/` (git-ignored), starts the repository's own
`docker-compose.yml` and `docker-compose.warehouse.yml` plus `examples/event-feedback/docker-compose.yml` (LabelHive and its
Postgres), and waits until the survey service, LabelHive and Trino answer. Ports: survey service 18007, Trino 18080, MinIO console
19001, LabelHive 18010. `run.sh load` can be repeated; a second run changes nothing. It prints one `OK name=value` line per count and
`FAIL` for a wrong one (`--assert` makes that the exit code). CI runs exactly this: job **example** in `.github/workflows/ci.yml`.

## What it does, step by step

| | step | what you see | asserted |
|---|---|---|---|
| 1 | Create the survey from `survey.json` (`POST /api/surveys`, `PUT …/draft`, `…/publish`) | `OK survey=<id>` | |
| 2 | Import `recipients.csv` as a recipient list, create a campaign with *carry attributes* on, add the list's people | `recipients_imported`, `campaign_recipients` | 200, 200 |
| 3 | `POST /api/campaigns/<id>/links`: one personal link per person (`/r/k/<token>`) | `personal_links` | 200 |
| 4 | For each link, as a respondent would: `GET /r/k/<token>/form`, then `POST /r/k/<token>/responses` **with no credentials** | `submitted_new=200`, `campaign_responded` | 200 |
| 5 | Export: the wide CSV (`export?format=csv`) and the LabelHive feed (`export?format=labelhive`) | `export_wide_rows`, `export_labelhive_lines` | 200, 400 (2 free-text answers per response) |
| 6 | Wait for the warehouse sink, ask Trino | `warehouse_responses`, `warehouse_answers` | 200, 1477 (5 answers per response plus one per picked topic) |
| 7 | LabelHive: two jobs, **sentiment** (positive / negative / mixed / off_topic, single choice) and **topic** (the 8 topics or `none`, multiple choice), 400 units each, the 40 gold answers loaded as gold | `labelhive_*_units`, `*_gold_units` | 400, 40 |
| 8 | Three labellers (`alice`, `bob`, `carol`) work through the LabelHive feed; each unit gets 3 judgments. Then the consensus labels come back (`GET /api/jobs/<id>/results`) into `out/labels.csv` and the Trino table `iceberg.surveys.labels`; `queries.sql` runs | `*_results`, `*_judgments_per_unit`, accuracy, `nps_by_segment_total` | 400 results, 3 per unit, accuracy ≥ 0.80 |

### The survey, the campaign, the link

The template is in the builder's template picker (**Conference session feedback**). A campaign's people and links look like those in
[CAMPAIGNS.md](CAMPAIGNS.md): *Campaigns → Send & track* shows 200 people and, once every link has been used, 200 answered.

| | |
|---|---|
| ![Choose a template](screenshots/builder-templates.png) | ![Campaigns](screenshots/survey3-2-campaigns.png) |
| ![People and links](screenshots/survey3-4-launch-people.png) | ![A personal link on a phone](screenshots/survey3-6-respondent-phone.png) |
| ![Tracking after responses](screenshots/survey3-10-tracking-after-response.png) | |

**These pictures are from the SURVEY-2 and SURVEY-3 pages, not of this dataset.** The sandbox this change was written in had no
browser, so no new screenshots were taken. `examples/event-feedback/screenshots.sh <personal link>` takes the respondent page; the author
screens need a signed-in browser session (`npm run screenshots` in `backend/src/main/web`). LabelHive's labelling and results screens are
in its own docs; its UI is not part of the example's compose stack (the loader uses its API), start the frontend from the labelhive
repository against port 18010 to look at the jobs.

### The data, and where its labels come from

200 responses, 400 free-text answers. The generator builds each answer from phrase banks, so it knows the truth: 167 positive,
95 negative, 87 mixed and 51 off-topic ("n/a", "Can I get a receipt for my ticket?"), about 55% naming a topic. Sentiment depends on the
person's segment: speakers are happy, sponsors are not:

| segment | responses | promoters | detractors | NPS |
|---|---|---|---|---|
| attendee | 94 | 22 | 32 | -10.6 |
| speaker | 27 | 17 | 4 | 48.1 |
| sponsor | 31 | 7 | 17 | -32.3 |
| student | 48 | 15 | 17 | -4.2 |

(That is `queries.sql` cell 1, computed here straight from the dataset; Trino must give the same numbers.)

`gold.csv` is a stratified pick of 40 of the 400 answers; the generator picks them by class and topic, and a person read all 40 and
checked each sentiment and topic label against the text (none needed changing). `row` is the line in `responses.jsonl` (0-based).

### The labellers

The simulated labellers are seeded, so a run is repeatable: each answers with the true label with probability 0.85 and otherwise with a
wrong one, so the consensus of three is usually right and sometimes not. That shows what LabelHive reports: agreement per unit, gold accuracy
per worker, and consensus. The loader checks the consensus against the hidden truth: at least 80% right for both jobs. To replay only the gold
set instead (every labeller answers the 40 gold units exactly, so gold accuracy is 1.0), run `run.sh load --jobs-name gold --labellers gold`,
which makes a second pair of jobs. With `--labellers none` the loader stops after loading the units, so people can label them in
LabelHive; run it again afterwards to pull the labels.

The feed stops handing a labeller work once they have no gold left, so the loader tops up any unit that is still short of its three judgments
using the same judgment endpoint (it prints `topped_up=<n>`).

### The warehouse

[`queries.sql`](../examples/event-feedback/queries.sql) has cells `-- %% title`; `run_queries.py --campaign <id>` runs them through Trino's REST API
and prints the tables (or paste a cell into any notebook):

1. **NPS by segment**: the table above.
2. **Sentiment by session**: the LabelHive labels (`iceberg.surveys.labels`) joined to each person's session choice in `answers`.
3. **Top improvement topics**: the negative and mixed answers to "What should improve?", counted by topic label.
4. Labelled answers by segment.

The warehouse holds no emails or names; respondents are the per-campaign pseudonyms of [WAREHOUSE.md](WAREHOUSE.md), and the join to
the labels uses the response (submission) id.

## Against the lab (mp cluster) or any other deployment

Skip `run.sh up`. Point the loader at the services with environment variables ([`.env.example`](../examples/event-feedback/.env.example)):

```bash
export SURVEY_URL=https://survey.lab.example SURVEY_TOKEN=<an API_TOKENS entry of that service>
export TRINO_URL=https://trino.lab.example          # no Trino authentication is implemented here; use --no-warehouse without it
export LABELHIVE_URL=https://labelhive.lab.example LABELHIVE_TOKEN=<a SERVICE token from POST /api/tokens, an admin session>
python3 examples/event-feedback/load.py --labellers none
```

A deployed LabelHive signs people in with OIDC and has no `X-User-Id` identity, so the simulated labellers (`--labellers simulate`) only work on the
local stack (the debug profile); in the lab, label the two jobs in LabelHive with real people, then run the command again to pull the labels.
Responses are real submissions to the lab's survey service: use a throwaway campaign there. This has not been run against the lab (see below).

## Not verified here

Written and checked in a sandbox without Docker and without access to the lab:

* run here: `mvn test` (including `EventFeedbackExampleTest`, which replays all 200 responses through the personal links), the Python tests, and the
  survey half of `load.py` (steps 1-6 up to the export) against the built jar, with stand-ins for LabelHive and Trino;
* **not run here**: the compose stack, the warehouse sink with this data, LabelHive's real feed and results, the Trino SQL, and the CI job.
  The first CI run of job **example** is the proof; if a count differs it names it (`FAIL <name>=<actual> (expected <n>)`).

## Limits

* The simulated labellers are not people; the accuracy shows the pipeline works, not how well people label this data.
* The local stack uses LabelHive's `debug` profile and a throwaway survey API token: never use that configuration for anything but a laptop or CI.
* The older, smaller example in [examples/labeling](examples/labeling/README.md) and the warehouse seed in [examples/warehouse](examples/warehouse/) stay as they are.
