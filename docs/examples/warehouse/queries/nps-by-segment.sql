-- Net Promoter Score by segment: promoters (9-10) minus detractors (0-6), as a percentage of answers.
-- The segment is a recipient attribute, present on responses of campaigns that "carry attributes".
SELECT element_at(r.attributes, 'segment')                                              AS segment,
       count(*)                                                                         AS responses,
       count_if(a.value_number >= 9)                                                    AS promoters,
       count_if(a.value_number <= 6)                                                    AS detractors,
       round(100.0 * (count_if(a.value_number >= 9) - count_if(a.value_number <= 6)) / count(*), 1) AS nps
FROM iceberg.surveys.responses r
JOIN iceberg.surveys.answers a ON a.response_id = r.response_id AND a.question_type = 'NPS'
GROUP BY 1
ORDER BY 1
