-- The free-text answers, ready to hand to a labeling tool (see docs/examples/labeling): one row per answer.
SELECT a.response_id, a.campaign_id, a.question, a.value AS text, element_at(r.attributes, 'segment') AS segment
FROM iceberg.surveys.answers a
JOIN iceberg.surveys.responses r ON r.response_id = a.response_id
WHERE a.question_type IN ('SHORT_TEXT', 'LONG_TEXT') AND a.value IS NOT NULL
ORDER BY a.response_id
