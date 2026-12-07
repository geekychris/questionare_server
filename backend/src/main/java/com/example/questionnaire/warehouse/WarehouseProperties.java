package com.example.questionnaire.warehouse;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** The warehouse sink (app.warehouse.*, docs/WAREHOUSE.md). Off unless {@code url} (a Trino JDBC URL) is set. */
@Component
@ConfigurationProperties(prefix = "app.warehouse")
public class WarehouseProperties {

    private String url = "";
    private String user = "questionnaire";
    private String passwordFile = "";
    private String catalog = "iceberg";
    private String schema = "surveys";
    private long pollMillis = 30000;
    private int batchSize = 500;
    private int statementTimeoutSeconds = 120;
    /** The sink reads only events older than this, so a transaction that commits late is not skipped by the checkpoint. */
    private int lagSeconds = 10;

    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url == null ? "" : url.trim(); }
    public String getUser() { return user; }
    public void setUser(String user) { this.user = user; }
    public String getPasswordFile() { return passwordFile; }
    public void setPasswordFile(String passwordFile) { this.passwordFile = passwordFile == null ? "" : passwordFile.trim(); }
    public String getCatalog() { return catalog; }
    public void setCatalog(String catalog) { this.catalog = catalog; }
    public String getSchema() { return schema; }
    public void setSchema(String schema) { this.schema = schema; }
    public long getPollMillis() { return pollMillis; }
    public void setPollMillis(long pollMillis) { this.pollMillis = pollMillis; }
    public int getBatchSize() { return batchSize; }
    public void setBatchSize(int batchSize) { this.batchSize = Math.max(1, batchSize); }
    public int getStatementTimeoutSeconds() { return statementTimeoutSeconds; }
    public void setStatementTimeoutSeconds(int s) { this.statementTimeoutSeconds = s; }

    public int getLagSeconds() { return lagSeconds; }
    public void setLagSeconds(int lagSeconds) { this.lagSeconds = Math.max(0, lagSeconds); }

    public boolean enabled() {
        return !url.isEmpty();
    }

    /** Qualified table name, e.g. {@code iceberg.surveys.responses}. */
    public String table(String name) {
        return catalog + "." + schema + "." + name;
    }
}
