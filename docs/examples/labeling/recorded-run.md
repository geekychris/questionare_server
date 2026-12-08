# Recorded run: labelling the example campaign

A real run of the application (dev profile, H2, the 60 example responses from `scripts/labeling-demo.sh`, which needs `RESPONDENT_BOT_CHECK=false RESPONDENT_SUBMITS_PER_HOUR=1000` on the server) against a **stand-in** LabelHive that labels by keyword. The consensus values below are therefore not human labels and the agreement numbers are fixed by the stand-in; the point is the flow and the shapes. Captured 2026-12-07. Screenshots of the dialog could not be taken in the build sandbox (no browser libraries); `backend/src/main/web/screenshots/capture-labeling.mjs` takes them.

## 1. Create a sentiment run for the "problems" question (3 judgments per item, one gold example)
```
POST /api/campaigns/1/labeling-runs
{
  "questions": [
    "problems"
  ],
  "preset": "SENTIMENT",
  "judgmentsPerItem": 3,
  "instructions": "Judge the tone, not the topic.",
  "gold": [
    {
      "text": "Love it, so fast and easy",
      "answer": {
        "choice": "positive"
      }
    }
  ]
}
```
```json
[
  {
    "id": 1,
    "campaignId": 1,
    "batchId": "74d347d0-4913-4209-a157-48fc716a9ceb",
    "question": "problems",
    "preset": "SENTIMENT",
    "templateType": "MULTIPLE_CHOICE",
    "labels": [
      "positive",
      "neutral",
      "negative",
      "mixed"
    ],
    "instructions": "Judge the tone, not the topic.",
    "judgmentsPerItem": 3,
    "goldCount": 1,
    "redact": true,
    "attributesAllowed": false,
    "attributeKeys": [],
    "allowedBy": null,
    "allowedAt": null,
    "labelhiveJobId": 41,
    "state": "RUNNING",
    "itemCount": 36,
    "pushedCount": 36,
    "completedCount": 0,
    "labeledCount": 0,
    "meanAgreement": null,
    "goldAccuracy": null,
    "lastError": null,
    "createdAt": "2026-12-07T23:37:02.855149",
    "lastPulledAt": null
  }
]
```

## 2. A gold answer the template would reject is refused up front (nothing is sent)
```
{"questions":["problems"],"preset":"SENTIMENT","gold":[{"text":"x","answer":{"choice":"ecstatic"}}]}
```
```json
{
  "status": 400,
  "message": "gold answer {\"choice\":\"ecstatic\"} does not fit sentiment labelling: choose one of positive, neutral, negative, mixed"
}
```

## 3. Pull the labels now
```json
{
  "id": 1,
  "campaignId": 1,
  "batchId": "74d347d0-4913-4209-a157-48fc716a9ceb",
  "question": "problems",
  "preset": "SENTIMENT",
  "templateType": "MULTIPLE_CHOICE",
  "labels": [
    "positive",
    "neutral",
    "negative",
    "mixed"
  ],
  "instructions": "Judge the tone, not the topic.",
  "judgmentsPerItem": 3,
  "goldCount": 1,
  "redact": true,
  "attributesAllowed": false,
  "attributeKeys": [],
  "allowedBy": null,
  "allowedAt": null,
  "labelhiveJobId": 41,
  "state": "COMPLETED",
  "itemCount": 36,
  "pushedCount": 36,
  "completedCount": 35,
  "labeledCount": 35,
  "meanAgreement": 0.89,
  "goldAccuracy": 1,
  "lastError": null,
  "createdAt": "2026-12-07T23:37:02.855149",
  "lastPulledAt": "2026-12-07T23:37:03.364189092"
}
```

## 4. Labels per response (first entries)
```json
{
  "problems": [
    {
      "submissionId": "c428f364-6ce0-44aa-aeb2-0f744aeee85d",
      "text": "The team plan is too expensive for what it does.",
      "label": "negative",
      "agreement": 0.67,
      "status": "FINAL",
      "gold": false,
      "goldCorrect": null
    },
    {
      "submissionId": "73edebc3-6da4-483e-b648-26efcaa72518",
      "text": "The app froze twice while saving.",
      "label": "neutral",
      "agreement": 1,
      "status": "FINAL",
      "gold": false,
      "goldCorrect": null
    },
    {
      "submissionId": "9df06f2c-d692-4e7a-9290-110a4e591fdc",
      "text": "Too many clicks to export a report.",
      "label": "neutral",
      "agreement": 1,
      "status": "FINAL",
      "gold": false,
      "goldCorrect": null
    }
  ]
}
```

## 5. What LabelHive was sent for two items (a pseudonymous id and the answer text; no email, name or recipient id)
```json
[
  {
    "externalId": "lbl-24b3533dbe7b4187b92e6ffee2af24e0",
    "payload": {
      "text": "The team plan is too expensive for what it does.",
      "question": "What frustrates you or is missing?"
    }
  },
  {
    "externalId": "lbl-888a43d397e2151b579072800f56f551",
    "payload": {
      "text": "The app froze twice while saving.",
      "question": "What frustrates you or is missing?"
    }
  }
]
```
