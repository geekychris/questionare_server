package com.example.questionnaire.labelhive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The LabelHive integration (app.labelhive.*, docs/LABELING.md). Off unless {@code enabled}. The token is a LabelHive
 * {@code SERVICE} token; it is read from {@code token-file} on each call when that is set, so rotation needs no restart.
 */
@Component
@ConfigurationProperties(prefix = "app.labelhive")
public class LabelHiveProperties {

    private boolean enabled = false;
    private String baseUrl = "";
    private String token = "";
    private String tokenFile = "";
    private long pollMillis = 60000;
    private int timeoutMillis = 15000;
    private int chunkSize = 500;
    private int maxAttempts = 3;
    private long retryBackoffMillis = 300;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String v) { this.baseUrl = v == null ? "" : v.trim().replaceAll("/+$", ""); }
    public String getToken() { return token; }
    public void setToken(String v) { this.token = v == null ? "" : v.trim(); }
    public String getTokenFile() { return tokenFile; }
    public void setTokenFile(String v) { this.tokenFile = v == null ? "" : v.trim(); }
    public long getPollMillis() { return pollMillis; }
    public void setPollMillis(long v) { this.pollMillis = v; }
    public int getTimeoutMillis() { return timeoutMillis; }
    public void setTimeoutMillis(int v) { this.timeoutMillis = v; }
    public int getChunkSize() { return chunkSize; }
    public void setChunkSize(int v) { this.chunkSize = Math.max(1, Math.min(v, 5000)); }
    public int getMaxAttempts() { return maxAttempts; }
    public void setMaxAttempts(int v) { this.maxAttempts = Math.max(1, v); }
    public long getRetryBackoffMillis() { return retryBackoffMillis; }
    public void setRetryBackoffMillis(long v) { this.retryBackoffMillis = Math.max(0, v); }

    /** Usable: switched on, with a base URL and a token. */
    public boolean ready() {
        return enabled && !baseUrl.isEmpty() && !resolvedToken().isEmpty();
    }

    public String resolvedToken() {
        if (!token.isEmpty() || tokenFile.isEmpty()) {
            return token;
        }
        try {
            return Files.readString(Path.of(tokenFile), StandardCharsets.UTF_8).trim();
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }
}
