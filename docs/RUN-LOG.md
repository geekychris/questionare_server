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
