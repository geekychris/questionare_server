package com.example.questionnaire.warehouse;

import java.util.List;

/**
 * The warehouse's tables, as one definition: DDL, MERGE statements and docs/contract/warehouse-tables.md
 * are all generated from it. Every column added later goes in a numbered {@link Migration}, nullable.
 */
public final class WarehouseTables {

    private WarehouseTables() {
    }

    /** {@code pii}: none | pseudonymous-identifier | quasi-identifier | may-contain-pii. */
    public record Column(String name, String type, String pii, String description) {
    }

    public record Table(String name, List<String> key, List<Column> columns, String description) {
        public Column column(String n) {
            return columns.stream().filter(c -> c.name().equals(n)).findFirst().orElseThrow();
        }
    }

    /** An additive schema change, applied once; {@code version} is recorded in warehouse_schema_version. */
    public record Migration(int version, List<String> statements) {
    }

    static Column c(String n, String t, String pii, String d) {
        return new Column(n, t, pii, d);
    }

    static Column c(String n, String t, String d) {
        return new Column(n, t, "none", d);
    }

    public static final String TSTZ = "timestamp(6) with time zone";
    public static final String MAP = "map(varchar, varchar)";

    public static final Table SURVEYS = new Table("surveys", List.of("survey_id"), List.of(
            c("survey_id", "bigint", "Survey id"),
            c("survey_key", "varchar", "Stable key of the survey"),
            c("name", "varchar", "Survey title"),
            c("description", "varchar", "Survey description"),
            c("created_at", TSTZ, "When the survey was created"),
            c("row_hash", "varchar", "Hash of the row, so unchanged rows are not rewritten")),
            "One row per survey (the definition).");

    public static final Table QUESTIONS = new Table("questions", List.of("survey_id", "survey_version", "qid"), List.of(
            c("survey_id", "bigint", "Survey id"),
            c("survey_version", "integer", "Survey version number"),
            c("qid", "varchar", "Question id within the version"),
            c("machine_name", "varchar", "Stable column name of the question across versions"),
            c("question_type", "varchar", "SINGLE_CHOICE, MULTIPLE_CHOICE, RATING, NPS, SHORT_TEXT, LONG_TEXT, YES_NO, DATE or OTHER"),
            c("text", "varchar", "Question text"),
            c("required", "boolean", "Whether an answer is required"),
            c("order_index", "integer", "Position within the survey"),
            c("option_codes", "varchar", "Comma-separated option value codes, for choice questions"),
            c("row_hash", "varchar", "Hash of the row")),
            "One row per question per survey version.");

    public static final Table CAMPAIGNS = new Table("campaigns", List.of("campaign_id"), List.of(
            c("campaign_id", "bigint", "Campaign id"),
            c("survey_id", "bigint", "Survey id"),
            c("survey_version", "integer", "Survey version the campaign runs"),
            c("name", "varchar", "Campaign name"),
            c("start_date", TSTZ, "Opens at"),
            c("end_date", TSTZ, "Closes at"),
            c("status", "varchar", "open, scheduled or closed (as of the last sync)"),
            c("require_login", "boolean", "Respondents must sign in"),
            c("allow_edit", "boolean", "Respondents may edit their answers"),
            c("carry_attributes", "boolean", "Recipient attributes travel with responses"),
            c("created_at", TSTZ, "When the campaign was created"),
            c("row_hash", "varchar", "Hash of the row")),
            "One row per campaign (a survey sent to a list of people, or an open link).");

    public static final Table RECIPIENTS = new Table("recipients", List.of("campaign_id", "recipient_pseudonym"), List.of(
            c("campaign_id", "bigint", "Campaign id"),
            c("recipient_pseudonym", "varchar", "pseudonymous-identifier", "Campaign-scoped pseudonym; never an email or a name"),
            c("status", "varchar", "PENDING, INVITED, STARTED, RESPONDED, OPTED_OUT or BOUNCED"),
            c("invited_at", TSTZ, "When the invitation was sent"),
            c("responded_at", TSTZ, "When the recipient responded"),
            c("reminder_count", "integer", "Reminders sent"),
            c("attributes", MAP, "quasi-identifier", "Segment attributes, only for campaigns that carry attributes"),
            c("row_hash", "varchar", "Hash of the row")),
            "One row per recipient of a personal-link campaign, pseudonymous.");

    public static final Table RESPONSES = new Table("responses", List.of("response_id"), List.of(
            c("response_id", "varchar", "Response (submission) id"),
            c("campaign_id", "bigint", "Campaign id"),
            c("survey_id", "bigint", "Survey id"),
            c("survey_version", "integer", "Survey version answered"),
            c("respondent_id", "varchar", "pseudonymous-identifier", "Campaign-scoped pseudonym; null for anonymous open-link responses"),
            c("submitted_at", TSTZ, "When the response was first submitted"),
            c("edited_at", TSTZ, "When it was last edited, if ever"),
            c("revision", "integer", "Revision loaded (1 = as first submitted)"),
            c("attributes", MAP, "quasi-identifier", "Recipient attributes, only for campaigns that carry attributes"),
            c("last_event_id", "varchar", "Id of the event this row was loaded from"),
            c("loaded_at", TSTZ, "When the sink wrote the row")),
            "One row per response, at its latest revision.");

    public static final Table ANSWERS = new Table("answers", List.of("response_id", "question"), List.of(
            c("response_id", "varchar", "Response id"),
            c("campaign_id", "bigint", "Campaign id"),
            c("survey_id", "bigint", "Survey id"),
            c("survey_version", "integer", "Survey version answered"),
            c("question", "varchar", "Question machine name"),
            c("question_type", "varchar", "Question type"),
            c("value", "varchar", "may-contain-pii", "The answer as text (free text can contain personal data)"),
            c("value_number", "double", "Numeric answer (rating, NPS), else null"),
            c("value_choice", "varchar", "Picked option's value code, else null; one row per picked option")),
            "Long format: one row per answer (per picked option for multiple choice).");

    public static final List<Table> ALL = List.of(SURVEYS, QUESTIONS, CAMPAIGNS, RECIPIENTS, RESPONSES, ANSWERS);

    /** Migrations after v1 (the tables above). Empty so far: the mechanism is covered by tests. */
    public static final List<Migration> MIGRATIONS = List.of();
}
