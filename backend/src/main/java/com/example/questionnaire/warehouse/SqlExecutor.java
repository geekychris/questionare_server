package com.example.questionnaire.warehouse;

import java.util.List;
import java.util.Map;

/** The one door to the warehouse: Trino over JDBC in production, a recorder in unit tests. */
public interface SqlExecutor {

    void execute(String sql);

    /** Rows as column-name (lower case) to value. */
    List<Map<String, Object>> query(String sql);
}
