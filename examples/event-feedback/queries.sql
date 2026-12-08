-- Event feedback example: the warehouse side (SURVEY-6). Notebook style: each "-- %% title" starts a cell, one statement per cell.
-- Run them with   python3 run_queries.py --campaign <id>      (Trino REST, no extra packages)
-- or paste a cell into any Trino client / notebook. ${campaign_id} is replaced by run_queries.py.
-- Catalog iceberg, schema surveys: the response sink fills responses and answers; load.py fills labels.

-- %% setup: the labels table (load.py creates it and loads the LabelHive results into it)
CREATE TABLE IF NOT EXISTS iceberg.surveys.labels (
    campaign_id        bigint,
    submission_id      varchar,
    field              varchar,
    sentiment          varchar,
    topics             array(varchar),
    sentiment_agreement double,
    topic_agreement    double,
    is_gold            boolean
)

-- %% NPS by segment (promoters 9-10 minus detractors 0-6, as a percentage of answers)
SELECT element_at(r.attributes, 'segment')                                                         AS segment,
       count(*)                                                                                    AS responses,
       count_if(a.value_number >= 9)                                                               AS promoters,
       count_if(a.value_number <= 6)                                                               AS detractors,
       round(100.0 * (count_if(a.value_number >= 9) - count_if(a.value_number <= 6)) / count(*), 1) AS nps
FROM iceberg.surveys.responses r
JOIN iceberg.surveys.answers a ON a.response_id = r.response_id AND a.question_type = 'NPS'
WHERE r.campaign_id = ${campaign_id}
GROUP BY 1
ORDER BY 1

-- %% Sentiment by session (LabelHive consensus labels of both free-text answers, joined to the session each person chose)
SELECT s.value_choice                                                          AS session,
       count(*)                                                                AS answers,
       count_if(l.sentiment = 'positive')                                      AS positive,
       count_if(l.sentiment = 'negative')                                      AS negative,
       count_if(l.sentiment = 'mixed')                                         AS mixed,
       count_if(l.sentiment = 'off_topic')                                     AS off_topic,
       round(100.0 * count_if(l.sentiment = 'positive') / count(*), 1)         AS pct_positive
FROM iceberg.surveys.labels l
JOIN iceberg.surveys.answers s ON s.response_id = l.submission_id AND s.question = 'session'
WHERE l.campaign_id = ${campaign_id}
GROUP BY 1
ORDER BY pct_positive DESC, 1

-- %% Top improvement topics (what people criticise in "What should improve?": negative or mixed answers, by topic label)
SELECT t.topic                                   AS topic,
       count(*)                                  AS mentions,
       count_if(l.sentiment = 'negative')        AS negative,
       count_if(l.sentiment = 'mixed')           AS mixed
FROM iceberg.surveys.labels l
CROSS JOIN UNNEST(l.topics) AS t(topic)
WHERE l.campaign_id = ${campaign_id}
  AND l.field = 'improve'
  AND l.sentiment IN ('negative', 'mixed')
  AND t.topic <> 'none'
GROUP BY 1
ORDER BY mentions DESC, 1

-- %% Labelled answers by segment (the segment travels with the response as a recipient attribute; no emails or names in the warehouse)
SELECT element_at(r.attributes, 'segment') AS segment,
       count(*)                            AS answers,
       count_if(l.sentiment = 'positive')  AS positive,
       count_if(l.sentiment = 'negative')  AS negative
FROM iceberg.surveys.labels l
JOIN iceberg.surveys.responses r ON r.response_id = l.submission_id
WHERE l.campaign_id = ${campaign_id}
GROUP BY 1
ORDER BY 1
