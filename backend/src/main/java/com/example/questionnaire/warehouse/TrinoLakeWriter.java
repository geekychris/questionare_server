package com.example.questionnaire.warehouse;

import com.example.questionnaire.warehouse.WarehouseTables.Column;
import com.example.questionnaire.warehouse.WarehouseTables.Migration;
import com.example.questionnaire.warehouse.WarehouseTables.Table;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Renders the sink's operations as Trino SQL against an Iceberg catalog (Nessie) and runs them through a {@link SqlExecutor}. */
public class TrinoLakeWriter implements LakeWriter {

    static final String VERSION_TABLE = "warehouse_schema_version";
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSS");

    private final SqlExecutor sql;
    private final WarehouseProperties props;
    private final List<Migration> migrations;

    public TrinoLakeWriter(SqlExecutor sql, WarehouseProperties props, List<Migration> migrations) {
        this.sql = sql;
        this.props = props;
        this.migrations = migrations;
    }

    // ---- schema

    @Override
    public void ensureSchema() {
        sql.execute("CREATE SCHEMA IF NOT EXISTS " + props.getCatalog() + "." + props.getSchema());
        sql.execute("CREATE TABLE IF NOT EXISTS " + props.table(VERSION_TABLE)
                + " (version integer, applied_at " + WarehouseTables.TSTZ + ") WITH (format = 'PARQUET')");
        int applied = 0;
        for (Map<String, Object> r : sql.query("SELECT max(version) AS v FROM " + props.table(VERSION_TABLE))) {
            if (r.get("v") != null) {
                applied = ((Number) r.get("v")).intValue();
            }
        }
        if (applied < 1) {
            for (Table t : WarehouseTables.ALL) {
                sql.execute(createTable(t));
            }
            recordVersion(1);
            applied = 1;
        }
        for (Migration m : migrations.stream().sorted(java.util.Comparator.comparingInt(Migration::version)).toList()) {
            if (m.version() > applied) {
                m.statements().forEach(sql::execute);
                recordVersion(m.version());
            }
        }
    }

    private void recordVersion(int v) {
        sql.execute("INSERT INTO " + props.table(VERSION_TABLE) + " VALUES (" + v + ", current_timestamp)");
    }

    String createTable(Table t) {
        String cols = t.columns().stream().map(c -> c.name() + " " + c.type()).collect(Collectors.joining(", "));
        return "CREATE TABLE IF NOT EXISTS " + props.table(t.name()) + " (" + cols + ") WITH (format = 'PARQUET')";
    }

    // ---- dimensions

    @Override
    public Map<String, String> hashes(Table table) {
        Map<String, String> out = new LinkedHashMap<>();
        String keys = String.join(", ", table.key());
        for (Map<String, Object> r : sql.query("SELECT " + keys + ", row_hash FROM " + props.table(table.name()))) {
            out.put(table.key().stream().map(k -> String.valueOf(r.get(k))).collect(Collectors.joining("|")), String.valueOf(r.get("row_hash")));
        }
        return out;
    }

    @Override
    public void upsert(Table table, List<Map<String, Object>> rows) {
        for (int i = 0; i < rows.size(); i += 200) {
            sql.execute(merge(table, rows.subList(i, Math.min(rows.size(), i + 200)), "t.row_hash <> s.row_hash"));
        }
    }

    // ---- responses and answers

    @Override
    public Map<String, Integer> revisions(Collection<String> ids) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        for (Map<String, Object> r : sql.query("SELECT response_id, revision FROM " + props.table("responses")
                + " WHERE response_id IN (" + literals(ids) + ")")) {
            out.put(String.valueOf(r.get("response_id")), ((Number) r.get("revision")).intValue());
        }
        return out;
    }

    @Override
    public void upsertResponses(List<ResponseRow> rows) {
        List<Map<String, Object>> maps = new ArrayList<>();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        for (ResponseRow r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("response_id", r.responseId());
            m.put("campaign_id", r.campaignId());
            m.put("survey_id", r.surveyId());
            m.put("survey_version", r.surveyVersion());
            m.put("respondent_id", r.respondentId());
            m.put("submitted_at", r.submittedAt());
            m.put("edited_at", r.editedAt());
            m.put("revision", r.revision());
            m.put("attributes", r.attributes());
            m.put("last_event_id", r.lastEventId());
            m.put("loaded_at", now);
            maps.add(m);
        }
        for (int i = 0; i < maps.size(); i += 200) {
            sql.execute(merge(WarehouseTables.RESPONSES, maps.subList(i, Math.min(maps.size(), i + 200)), "s.revision > t.revision"));
        }
    }

    @Override
    public void replaceAnswers(Collection<String> responseIds, List<AnswerRow> answers) {
        if (responseIds.isEmpty()) {
            return;
        }
        sql.execute("DELETE FROM " + props.table("answers") + " WHERE response_id IN (" + literals(responseIds) + ")");
        List<Column> cols = WarehouseTables.ANSWERS.columns();
        for (int i = 0; i < answers.size(); i += 200) {
            String values = answers.subList(i, Math.min(answers.size(), i + 200)).stream().map(a -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("response_id", a.responseId());
                m.put("campaign_id", a.campaignId());
                m.put("survey_id", a.surveyId());
                m.put("survey_version", a.surveyVersion());
                m.put("question", a.question());
                m.put("question_type", a.questionType());
                m.put("value", a.value());
                m.put("value_number", a.valueNumber());
                m.put("value_choice", a.valueChoice());
                return tuple(cols, m);
            }).collect(Collectors.joining(", "));
            sql.execute("INSERT INTO " + props.table("answers") + " ("
                    + cols.stream().map(Column::name).collect(Collectors.joining(", ")) + ") VALUES " + values);
        }
    }

    // ---- rendering

    String merge(Table t, List<Map<String, Object>> rows, String updateWhen) {
        List<Column> cols = t.columns();
        String names = cols.stream().map(Column::name).collect(Collectors.joining(", "));
        String values = rows.stream().map(r -> tuple(cols, r)).collect(Collectors.joining(", "));
        String on = t.key().stream().map(k -> "t." + k + " = s." + k).collect(Collectors.joining(" AND "));
        String set = cols.stream().filter(c -> !t.key().contains(c.name())).map(c -> c.name() + " = s." + c.name()).collect(Collectors.joining(", "));
        String ins = cols.stream().map(c -> "s." + c.name()).collect(Collectors.joining(", "));
        return "MERGE INTO " + props.table(t.name()) + " t USING (SELECT * FROM (VALUES " + values + ") AS v (" + names + ")) s ON " + on
                + " WHEN MATCHED AND " + updateWhen + " THEN UPDATE SET " + set
                + " WHEN NOT MATCHED THEN INSERT (" + names + ") VALUES (" + ins + ")";
    }

    private static String tuple(List<Column> cols, Map<String, Object> row) {
        return "(" + cols.stream().map(c -> literal(c.type(), row.get(c.name()))).collect(Collectors.joining(", ")) + ")";
    }

    static String str(String s) {
        return "'" + s.replace("'", "''") + "'";
    }

    static String literals(Collection<String> ids) {
        return ids.stream().map(TrinoLakeWriter::str).collect(Collectors.joining(", "));
    }

    /** A typed SQL literal; NULL is always cast so a column of nulls still has a type. */
    @SuppressWarnings("unchecked")
    static String literal(String type, Object v) {
        if (v == null) {
            return "CAST(NULL AS " + type + ")";
        }
        if (type.equals(WarehouseTables.MAP)) {
            Map<String, String> m = (Map<String, String>) v;
            if (m.isEmpty()) {
                return "MAP(CAST(ARRAY[] AS array(varchar)), CAST(ARRAY[] AS array(varchar)))";
            }
            return "MAP(ARRAY[" + m.keySet().stream().map(TrinoLakeWriter::str).collect(Collectors.joining(", ")) + "], ARRAY["
                    + m.values().stream().map(x -> x == null ? "CAST(NULL AS varchar)" : str(x)).collect(Collectors.joining(", ")) + "])";
        }
        if (type.startsWith("timestamp")) {
            OffsetDateTime t = (OffsetDateTime) v;
            return "CAST(TIMESTAMP '" + TS.format(t.withOffsetSameInstant(ZoneOffset.UTC)) + " UTC' AS " + type + ")";
        }
        return switch (type) {
            case "varchar" -> str(String.valueOf(v));
            case "boolean" -> String.valueOf(v);
            case "double" -> "CAST(" + v + " AS double)";
            case "bigint" -> "CAST(" + ((Number) v).longValue() + " AS bigint)";
            case "integer" -> "CAST(" + ((Number) v).intValue() + " AS integer)";
            default -> throw new IllegalArgumentException("unsupported column type " + type);
        };
    }
}
