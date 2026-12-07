package com.example.questionnaire.warehouse;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The SQL the sink sends, and the numbered-migration mechanism, against a recording executor. */
class TrinoLakeWriterTest {

    WarehouseProperties props = new WarehouseProperties();

    @Test
    void theSchemaIsCreatedOnceAndAMigrationIsAppliedOnceAndSkippedWhenAlreadyApplied() {
        RecordingSql sql = new RecordingSql();
        var addColumn = new WarehouseTables.Migration(2, List.of("ALTER TABLE iceberg.surveys.responses ADD COLUMN nps_bucket varchar"));
        new TrinoLakeWriter(sql, props, List.of(addColumn)).ensureSchema();
        assertThat(sql.statements).filteredOn(s -> s.startsWith("CREATE TABLE IF NOT EXISTS iceberg.surveys.responses")).hasSize(1);
        assertThat(sql.statements).filteredOn(s -> s.contains("ADD COLUMN nps_bucket")).hasSize(1);
        assertThat(sql.version).isEqualTo(2);

        int before = sql.statements.size();
        new TrinoLakeWriter(sql, props, List.of(addColumn)).ensureSchema(); // a restart
        List<String> after = sql.statements.subList(before, sql.statements.size());
        assertThat(after).noneMatch(s -> s.contains("ADD COLUMN"));
        assertThat(after).noneMatch(s -> s.startsWith("CREATE TABLE IF NOT EXISTS iceberg.surveys.responses ("));
    }

    @Test
    void everyTableIsCreatedAsParquetFromTheOneDefinition() {
        RecordingSql sql = new RecordingSql();
        new TrinoLakeWriter(sql, props, List.of()).ensureSchema();
        for (WarehouseTables.Table t : WarehouseTables.ALL) {
            assertThat(sql.statements).anyMatch(s -> s.startsWith("CREATE TABLE IF NOT EXISTS iceberg.surveys." + t.name() + " (") && s.contains("format = 'PARQUET'"));
        }
        assertThat(sql.statements).anyMatch(s -> s.contains("attributes map(varchar, varchar)"));
    }

    @Test
    void mergeIsKeyedUpdatesOnlyWhenNewerAndEscapesQuotes() {
        RecordingSql sql = new RecordingSql();
        TrinoLakeWriter w = new TrinoLakeWriter(sql, props, List.of());
        w.upsertResponses(List.of(new LakeWriter.ResponseRow("it's", 1, 2, 3, null, OffsetDateTime.parse("2026-12-01T10:00:00Z"), null, 2,
                Map.of("segment", "be'ta"), "evt")));
        String merge = sql.statements.get(0);
        assertThat(merge).startsWith("MERGE INTO iceberg.surveys.responses t USING")
                .contains("ON t.response_id = s.response_id")
                .contains("WHEN MATCHED AND s.revision > t.revision THEN UPDATE SET")
                .contains("'it''s'").contains("'be''ta'").contains("CAST(NULL AS varchar)");
    }

    @Test
    void answersAreDeletedThenInserted() {
        RecordingSql sql = new RecordingSql();
        new TrinoLakeWriter(sql, props, List.of()).replaceAnswers(List.of("a", "b"),
                List.of(new LakeWriter.AnswerRow("a", 1, 2, 3, "nps", "NPS", "9", 9.0, null)));
        assertThat(sql.statements.get(0)).isEqualTo("DELETE FROM iceberg.surveys.answers WHERE response_id IN ('a', 'b')");
        assertThat(sql.statements.get(1)).startsWith("INSERT INTO iceberg.surveys.answers (response_id, campaign_id").contains("CAST(9.0 AS double)");
    }

    @Test
    void anEmptyMapIsTypedAndNoPiiColumnExistsInAnyTable() {
        assertThat(TrinoLakeWriter.literal(WarehouseTables.MAP, new LinkedHashMap<String, String>())).isEqualTo("MAP(CAST(ARRAY[] AS array(varchar)), CAST(ARRAY[] AS array(varchar)))");
        for (WarehouseTables.Table t : WarehouseTables.ALL) {
            assertThat(t.columns()).extracting(WarehouseTables.Column::name).doesNotContain("email", "name_of_person", "recipient_email", "sub");
        }
    }
}
