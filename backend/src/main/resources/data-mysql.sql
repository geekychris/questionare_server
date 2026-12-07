-- Local-profile seed (MySQL): one published sample survey and a campaign for it. Guarded, so a restart
-- does not add it twice. Sign in as admin and use /builder to make more.
INSERT INTO surveys (survey_key, title, description, created_at)
SELECT 'developer_experience_survey', 'Developer Experience Survey', 'Help us improve our developer tools and processes', NOW()
WHERE NOT EXISTS (SELECT 1 FROM surveys WHERE survey_key = 'developer_experience_survey');

INSERT INTO survey_versions (survey_id, version_no, status, title, intro, created_at, published_at)
SELECT s.id, 1, 'PUBLISHED', s.title, s.description, NOW(), NOW() FROM surveys s
WHERE s.survey_key = 'developer_experience_survey'
  AND NOT EXISTS (SELECT 1 FROM survey_versions v WHERE v.survey_id = s.id);

INSERT INTO sections (survey_version_id, title, order_index)
SELECT v.id, NULL, 0 FROM survey_versions v JOIN surveys s ON s.id = v.survey_id
WHERE s.survey_key = 'developer_experience_survey'
  AND NOT EXISTS (SELECT 1 FROM sections x WHERE x.survey_version_id = v.id);

INSERT INTO questions (text, type, required, order_index, qid, machine_name, survey_version_id, section_id)
SELECT 'What is your primary programming language?', 'SINGLE_CHOICE', true, 1, 'seed-language', 'primary_language', v.id, x.id
FROM survey_versions v JOIN surveys s ON s.id = v.survey_id JOIN sections x ON x.survey_version_id = v.id
WHERE s.survey_key = 'developer_experience_survey'
  AND NOT EXISTS (SELECT 1 FROM questions q WHERE q.survey_version_id = v.id);

INSERT INTO answer_options (text, value_code, order_index, question_id)
SELECT o.t, o.c, o.i, q.id FROM questions q
JOIN (SELECT 'Java' t, 'java' c, 1 i UNION ALL SELECT 'Python', 'python', 2 UNION ALL SELECT 'JavaScript', 'javascript', 3
      UNION ALL SELECT 'Other', 'other', 4) o
WHERE q.qid = 'seed-language' AND NOT EXISTS (SELECT 1 FROM answer_options a WHERE a.question_id = q.id);

INSERT INTO questions (text, type, required, order_index, qid, machine_name, survey_version_id, section_id)
SELECT 'Which editor or IDE do you use?', 'SHORT_TEXT', false, 2, 'seed-editor', 'editor', v.id, x.id
FROM survey_versions v JOIN surveys s ON s.id = v.survey_id JOIN sections x ON x.survey_version_id = v.id
WHERE s.survey_key = 'developer_experience_survey'
  AND NOT EXISTS (SELECT 1 FROM questions q WHERE q.qid = 'seed-editor');

INSERT INTO campaigns (name, survey_version_id, active, require_login, invites_sent, created_at)
SELECT s.title, v.id, true, false, 0, NOW() FROM survey_versions v JOIN surveys s ON s.id = v.survey_id
WHERE s.survey_key = 'developer_experience_survey'
  AND NOT EXISTS (SELECT 1 FROM campaigns c WHERE c.survey_version_id = v.id);
