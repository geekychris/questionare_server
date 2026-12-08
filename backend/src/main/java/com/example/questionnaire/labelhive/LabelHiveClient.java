package com.example.questionnaire.labelhive;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * LabelHive's REST API over the JDK HttpClient: create a job, push items (in chunks, idempotent by external id),
 * read progress and results. 5xx and connection errors are retried with a short backoff, then raised as
 * {@link LabelHiveException}. Neither the token nor a request or response body is ever put in an exception or a log line.
 */
@Component
public class LabelHiveClient {

    private final LabelHiveProperties props;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http;

    public LabelHiveClient(LabelHiveProperties props) {
        this.props = props;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(Math.max(1, props.getTimeoutMillis()))).build();
    }

    /** Creates a job; returns its id. {@code job}: name, description, templateType, templateConfig, minJudgments, ... */
    public long createJob(Map<String, Object> job) {
        JsonNode r = call("POST", "/api/jobs", job);
        if (!r.hasNonNull("id")) {
            throw new LabelHiveException("LabelHive did not return a job id", 0);
        }
        return r.get("id").asLong();
    }

    /** Pushes units {externalId, payload, goldAnswer?} in chunks; returns the summed created/updated/unchanged/locked counts. */
    public Map<String, Object> bulkImport(long jobId, List<Map<String, Object>> units) {
        int created = 0, updated = 0, unchanged = 0, locked = 0;
        ArrayNode errors = json.createArrayNode();
        int size = props.getChunkSize();
        for (int i = 0; i < units.size(); i += size) {
            ObjectNode body = json.createObjectNode();
            body.set("units", json.valueToTree(units.subList(i, Math.min(units.size(), i + size))));
            JsonNode r = call("POST", "/api/jobs/" + jobId + "/units/bulk", body);
            created += r.path("created").asInt();
            updated += r.path("updated").asInt();
            unchanged += r.path("unchanged").asInt();
            locked += r.path("locked").asInt();
            r.path("errors").forEach(errors::add);
        }
        return Map.of("created", created, "updated", updated, "unchanged", unchanged, "locked", locked, "errors", errors);
    }

    /** One page of results: {progress, summary, items, nextCursor}. */
    public JsonNode results(long jobId, Long after, int limit) {
        return call("GET", "/api/jobs/" + jobId + "/results?limit=" + limit + (after == null ? "" : "&after=" + after), null);
    }

    /** Progress and summary only (first page, one item). */
    public JsonNode progress(long jobId) {
        return results(jobId, null, 1);
    }

    /** Every page of results merged: the first page's progress and summary, and all items. */
    public JsonNode resultsAll(long jobId) {
        ObjectNode merged = null;
        ArrayNode items = json.createArrayNode();
        Long after = null;
        do {
            JsonNode page = results(jobId, after, 500);
            if (merged == null) {
                merged = (ObjectNode) page.deepCopy();
            }
            page.path("items").forEach(items::add);
            after = page.hasNonNull("nextCursor") ? page.get("nextCursor").asLong() : null;
        } while (after != null);
        merged.set("items", items);
        merged.remove("nextCursor");
        return merged;
    }

    private JsonNode call(String method, String path, Object body) {
        String token = props.resolvedToken();
        if (props.getBaseUrl().isEmpty() || token.isEmpty()) {
            throw new LabelHiveException("LabelHive is not configured (app.labelhive.base-url and token)", 0);
        }
        byte[] payload;
        try {
            payload = body == null ? null : json.writeValueAsBytes(body);
        } catch (IOException e) {
            throw new LabelHiveException("cannot encode the request", 0);
        }
        LabelHiveException last = null;
        for (int attempt = 1; attempt <= props.getMaxAttempts(); attempt++) {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(props.getBaseUrl() + path))
                    .timeout(Duration.ofMillis(props.getTimeoutMillis()))
                    .header("Authorization", "Bearer " + token)
                    .header("Accept", "application/json");
            if (payload == null) {
                b.GET();
            } else {
                b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofByteArray(payload));
            }
            try {
                HttpResponse<byte[]> r = http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
                int s = r.statusCode();
                if (s >= 200 && s < 300) {
                    return r.body().length == 0 ? json.createObjectNode() : json.readTree(r.body());
                }
                String what = method + " " + path.replaceAll("\\?.*", "") + " returned " + s + errorText(r.body());
                last = new LabelHiveException("LabelHive: " + what, s);
                if (s < 500) {
                    throw last;                       // 4xx: retrying will not help
                }
            } catch (HttpTimeoutException e) {
                last = new LabelHiveException("LabelHive: " + method + " " + path.replaceAll("\\?.*", "") + " timed out", 0);
            } catch (IOException e) {
                last = new LabelHiveException("LabelHive: " + method + " " + path.replaceAll("\\?.*", "") + " failed ("
                        + e.getClass().getSimpleName() + ")", 0);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new LabelHiveException("LabelHive call interrupted", 0);
            }
            if (attempt < props.getMaxAttempts()) {
                sleep(props.getRetryBackoffMillis() * attempt);
            }
        }
        throw last;
    }

    /** The "error" field LabelHive returns for a 4xx/5xx, shortened; never the whole body. */
    private String errorText(byte[] body) {
        try {
            String e = json.readTree(body).path("error").asText("");
            return e.isEmpty() ? "" : ": " + (e.length() > 200 ? e.substring(0, 200) : e).replace(props.resolvedToken(), "***");
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static String utf8(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }
}
