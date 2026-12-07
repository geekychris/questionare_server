package com.example.questionnaire.migration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;

/**
 * Phase 1 of the legacy migration (docs/MIGRATION.md). Runs before any bean (so before Hibernate's
 * schema update): if the database still has the pre-SURVEY-2 {@code campaigns} table (the one with a
 * {@code title} column, i.e. the survey definition) it is renamed to {@code legacy_campaigns}, so
 * Hibernate can create the new {@code campaigns} table. Plain JDBC, so it works on H2 and MySQL;
 * a no-op on a fresh database or when already done.
 */
public class LegacyRenameProcessor implements BeanFactoryPostProcessor, EnvironmentAware {

    private static final Logger log = LoggerFactory.getLogger(LegacyRenameProcessor.class);

    private Environment env;

    @Override
    public void setEnvironment(Environment environment) {
        this.env = environment;
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        String url = env.getProperty("spring.datasource.url");
        if (url == null || url.isBlank()) {
            return;
        }
        try (Connection c = DriverManager.getConnection(url, env.getProperty("spring.datasource.username", ""),
                env.getProperty("spring.datasource.password", ""))) {
            if (renameIfLegacy(c)) {
                log.info("legacy migration phase 1: renamed table campaigns to legacy_campaigns");
            }
        } catch (SQLException e) {
            throw new IllegalStateException("legacy campaigns rename failed: " + e.getMessage(), e);
        }
    }

    /** True when the table was renamed. */
    public static boolean renameIfLegacy(Connection c) throws SQLException {
        if (tableExists(c, "campaigns") && columnExists(c, "campaigns", "title")
                && !tableExists(c, "surveys") && !tableExists(c, "legacy_campaigns")) {
            try (Statement s = c.createStatement()) {
                s.execute("ALTER TABLE campaigns RENAME TO legacy_campaigns");
            }
            return true;
        }
        return false;
    }

    public static boolean tableExists(Connection c, String table) throws SQLException {
        DatabaseMetaData md = c.getMetaData();
        try (ResultSet rs = md.getTables(c.getCatalog(), c.getSchema(), "%", new String[]{"TABLE", "BASE TABLE"})) {
            while (rs.next()) {
                if (table.equalsIgnoreCase(rs.getString("TABLE_NAME"))) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean columnExists(Connection c, String table, String column) throws SQLException {
        DatabaseMetaData md = c.getMetaData();
        try (ResultSet rs = md.getColumns(c.getCatalog(), c.getSchema(), "%", "%")) {
            while (rs.next()) {
                if (table.equalsIgnoreCase(rs.getString("TABLE_NAME"))
                        && column.toLowerCase(Locale.ROOT).equals(rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT))) {
                    return true;
                }
            }
        }
        return false;
    }
}
