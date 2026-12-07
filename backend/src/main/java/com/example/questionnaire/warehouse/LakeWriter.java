package com.example.questionnaire.warehouse;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * What the sink does to the warehouse, as operations rather than SQL: {@link TrinoLakeWriter} renders them
 * as Trino statements; tests use an in-memory implementation. Every operation is idempotent.
 */
public interface LakeWriter {

    /** Creates the schema and tables and applies pending migrations. */
    void ensureSchema();

    /** key (joined with '|') to row_hash of every row of a dimension table. */
    Map<String, String> hashes(WarehouseTables.Table table);

    /** Inserts rows with new keys and updates rows whose hash changed. Each row: column name to value. */
    void upsert(WarehouseTables.Table table, List<Map<String, Object>> rows);

    /** response_id to the revision loaded, for those present. */
    Map<String, Integer> revisions(Collection<String> responseIds);

    /** Inserts a response, or replaces it when the incoming revision is higher. */
    void upsertResponses(List<ResponseRow> rows);

    /** Deletes the answers of these responses and inserts the given ones. */
    void replaceAnswers(Collection<String> responseIds, List<AnswerRow> answers);

    record ResponseRow(String responseId, long campaignId, long surveyId, int surveyVersion, String respondentId,
                       OffsetDateTime submittedAt, OffsetDateTime editedAt, int revision, Map<String, String> attributes,
                       String lastEventId) {
    }

    record AnswerRow(String responseId, long campaignId, long surveyId, int surveyVersion, String question,
                     String questionType, String value, Double valueNumber, String valueChoice) {
    }

}
