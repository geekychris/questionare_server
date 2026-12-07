-- Response rate by campaign: of the people a campaign was sent to, how many answered.
-- Run in Trino (catalog iceberg, schema surveys): docs/WAREHOUSE.md.
SELECT c.campaign_id,
       c.name,
       count(*)                                                     AS recipients,
       count_if(r.status = 'RESPONDED')                             AS responded,
       round(100.0 * count_if(r.status = 'RESPONDED') / count(*), 1) AS response_rate_pct
FROM iceberg.surveys.campaigns c
JOIN iceberg.surveys.recipients r ON r.campaign_id = c.campaign_id
GROUP BY c.campaign_id, c.name
ORDER BY c.campaign_id
