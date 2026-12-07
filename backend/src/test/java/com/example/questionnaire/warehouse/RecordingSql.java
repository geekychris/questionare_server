package com.example.questionnaire.warehouse;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Records every statement; answers the schema-version query from the INSERTs it has seen. */
class RecordingSql implements SqlExecutor {

    final List<String> statements = new ArrayList<>();
    int version;

    @Override
    public void execute(String sql) {
        statements.add(sql);
        Matcher m = Pattern.compile("INSERT INTO \\S*warehouse_schema_version VALUES \\((\\d+),").matcher(sql);
        if (m.find()) {
            version = Integer.parseInt(m.group(1));
        }
    }

    @Override
    public List<Map<String, Object>> query(String sql) {
        statements.add(sql);
        if (sql.contains("max(version)")) {
            java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("v", version == 0 ? null : version);
            return List.of(row);
        }
        return List.of();
    }
}
