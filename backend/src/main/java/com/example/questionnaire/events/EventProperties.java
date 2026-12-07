package com.example.questionnaire.events;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Response events (app.events.*, docs/WAREHOUSE.md). Off unless {@code enabled}. With a bus configured
 * ({@code url} for an HTTP CloudEvents ingress, or {@code kafkaBootstrap}) events are published from the
 * outbox; with neither they are only stored (status UNPUBLISHED) for the warehouse sink to read.
 */
@Component
@ConfigurationProperties(prefix = "app.events")
public class EventProperties {

    private boolean enabled = false;
    /** HTTP CloudEvents ingress (structured mode POST). */
    private String url = "";
    /** File holding the bearer token for the ingress; read on each send so rotation needs no restart. */
    private String tokenFile = "";
    /** Kafka bootstrap servers; when set, Kafka is used instead of HTTP. */
    private String kafkaBootstrap = "";
    private String kafkaTopic = "survey.responses";
    private int maxAttempts = 12;
    private int retentionDays = 14;
    private int timeoutMillis = 10000;
    private int batchSize = 50;
    /** How long one Kafka send may wait for the broker before the row goes back to PENDING (kept short: it runs on the events scheduler). */
    private int kafkaSendTimeoutMillis = 3000;
    /** URI of the published data contract, sent as the CloudEvents {@code dataschema}. */
    private String dataschema = ResponseEventFactory.DEFAULT_DATA_SCHEMA;

    public String getDataschema() { return dataschema; }
    public void setDataschema(String d) { this.dataschema = d == null || d.isBlank() ? ResponseEventFactory.DEFAULT_DATA_SCHEMA : d.trim(); }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url == null ? "" : url.trim(); }
    public String getTokenFile() { return tokenFile; }
    public void setTokenFile(String tokenFile) { this.tokenFile = tokenFile == null ? "" : tokenFile.trim(); }
    public String getKafkaBootstrap() { return kafkaBootstrap; }
    public void setKafkaBootstrap(String v) { this.kafkaBootstrap = v == null ? "" : v.trim(); }
    public String getKafkaTopic() { return kafkaTopic; }
    public void setKafkaTopic(String kafkaTopic) { this.kafkaTopic = kafkaTopic; }
    public int getMaxAttempts() { return maxAttempts; }
    public void setMaxAttempts(int maxAttempts) { this.maxAttempts = Math.max(1, maxAttempts); }
    public int getRetentionDays() { return retentionDays; }
    public void setRetentionDays(int retentionDays) { this.retentionDays = Math.max(1, retentionDays); }
    public int getTimeoutMillis() { return timeoutMillis; }
    public void setTimeoutMillis(int timeoutMillis) { this.timeoutMillis = timeoutMillis; }
    public int getKafkaSendTimeoutMillis() { return kafkaSendTimeoutMillis; }
    public void setKafkaSendTimeoutMillis(int v) { this.kafkaSendTimeoutMillis = Math.max(100, v); }
    public int getBatchSize() { return batchSize; }
    public void setBatchSize(int batchSize) { this.batchSize = Math.max(1, batchSize); }

    /** Whether a bus is configured to publish to. */
    public boolean busConfigured() {
        return !kafkaBootstrap.isEmpty() || !url.isEmpty();
    }
}
