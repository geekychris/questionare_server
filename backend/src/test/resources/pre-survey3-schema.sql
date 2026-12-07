-- The tables SURVEY-3 changes, as they were before it (campaigns and user_responses without the new
-- columns, list entries without attributes), with a populated list. Applied before Hibernate runs
-- (ddl-auto=update) by the MySQL-dialect schema-upgrade tests. Written in the common subset of
-- MySQL and H2's MySQL mode.
CREATE TABLE recipient_lists (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(120) NOT NULL, owner_sub VARCHAR(128) NOT NULL, owner_name VARCHAR(128),
  created_at DATETIME(6) NOT NULL, updated_at DATETIME(6) NOT NULL, CONSTRAINT uk_recipient_list_owner_name UNIQUE (owner_sub, name));
CREATE TABLE recipient_list_entries (
  list_id BIGINT NOT NULL, position INT NOT NULL, email VARCHAR(254) NOT NULL, name VARCHAR(120), PRIMARY KEY (list_id, position));
INSERT INTO recipient_lists (id, name, owner_sub, owner_name, created_at, updated_at) VALUES (1, 'Before SURVEY-3', 'pau_owner', 'olga', '2026-01-01 10:00:00', '2026-01-01 10:00:00');
INSERT INTO recipient_list_entries (list_id, position, email, name) VALUES (1, 0, 'old@example.com', 'Old Entry');
CREATE TABLE campaigns (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(255) NOT NULL, survey_version_id BIGINT NOT NULL,
  start_date DATETIME(6), end_date DATETIME(6), active BIT NOT NULL, share_token VARCHAR(64), require_login BIT NOT NULL DEFAULT 0,
  owner_sub VARCHAR(128), owner_name VARCHAR(128), webhook_url VARCHAR(512), webhook_events VARCHAR(128),
  recipient_list_id BIGINT, invites_sent INT, created_at DATETIME(6), CONSTRAINT uk_campaign_share_token UNIQUE (share_token));
INSERT INTO campaigns (id, name, survey_version_id, active, share_token, require_login, created_at) VALUES (9001, 'Before SURVEY-3', 1, 1, 'PRESURVEY3TOKEN0000000', 0, '2026-01-01 10:00:00');
CREATE TABLE user_responses (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, question_id BIGINT NOT NULL, user_id VARCHAR(255) NOT NULL, text_response VARCHAR(2000),
  numeric_response DOUBLE, selected_option_id BIGINT, submission_date DATETIME(6) NOT NULL, submission_id VARCHAR(128),
  campaign_id BIGINT, survey_version_id BIGINT);
