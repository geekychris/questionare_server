package com.example.questionnaire.warehouse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/** A thin JDBC wrapper over Trino: one short-lived connection per statement, with a statement timeout. */
public class TrinoClient implements SqlExecutor {

    private final WarehouseProperties props;

    public TrinoClient(WarehouseProperties props) {
        this.props = props;
    }

    private Connection connect() throws SQLException {
        Properties p = new Properties();
        p.setProperty("user", props.getUser());
        if (!props.getPasswordFile().isEmpty()) {
            try {
                p.setProperty("password", Files.readString(Path.of(props.getPasswordFile()), StandardCharsets.UTF_8).trim());
            } catch (IOException e) {
                throw new SQLException("cannot read the warehouse password file", e);
            }
        }
        return DriverManager.getConnection(props.getUrl(), p);
    }

    @Override
    public void execute(String sql) {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.setQueryTimeout(props.getStatementTimeoutSeconds());
            s.execute(sql);
        } catch (SQLException e) {
            throw new WarehouseException("warehouse statement failed: " + abbreviate(sql) + ": " + e.getMessage(), e);
        }
    }

    @Override
    public List<Map<String, Object>> query(String sql) {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.setQueryTimeout(props.getStatementTimeoutSeconds());
            try (ResultSet rs = s.executeQuery(sql)) {
                ResultSetMetaData md = rs.getMetaData();
                List<Map<String, Object>> out = new ArrayList<>();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= md.getColumnCount(); i++) {
                        row.put(md.getColumnLabel(i).toLowerCase(), rs.getObject(i));
                    }
                    out.add(row);
                }
                return out;
            }
        } catch (SQLException e) {
            throw new WarehouseException("warehouse query failed: " + abbreviate(sql) + ": " + e.getMessage(), e);
        }
    }

    private static String abbreviate(String sql) {
        String one = sql.replaceAll("\\s+", " ");
        return one.length() > 160 ? one.substring(0, 160) + "…" : one;
    }

    /** A failed warehouse call; the sink leaves its checkpoint where it was. */
    public static class WarehouseException extends RuntimeException {
        public WarehouseException(String m, Throwable cause) {
            super(m, cause);
        }
    }
}
