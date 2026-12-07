# Labeling example: product feedback → LabelHive tasks

A small, synthetic, working example (60 responses, no real people).

| file | |
|---|---|
| `survey.json` | the product-feedback survey (a `PUT /api/surveys/{id}/draft` body) |
| `responses.jsonl` | 60 responses, answers keyed by machine name |
| `responses.csv` | the same, as a spreadsheet |
| `gold-labels.csv` | the sentiment (and topic) a person would give each free-text answer, for checking a labeler |
| `labelhive-tasks.jsonl` | what `export?format=labelhive` returns for the survey (ids normalised) |

## Run it

```bash
API_TOKEN=secret scripts/labeling-demo.sh http://localhost:8080     # needs curl, jq, python3
```

It imports and publishes the survey, creates a campaign, submits the 60 responses through `/r/<token>` like a
browser would, and writes `labeling-out/{responses.csv,labelhive-tasks.jsonl,schema.json}`.
`LabelingExampleTest` does the same inside the test suite and checks the export against these files.

## Then label

Load `labelhive-tasks.jsonl` into LabelHive (format is an **assumption**, see ../../EXPORT.md). Compare its
labels with `gold-labels.csv` (`row` is the line number in `responses.jsonl`, 0-based) and join them to the
warehouse table with `data.submission_id` and `data.field`.
