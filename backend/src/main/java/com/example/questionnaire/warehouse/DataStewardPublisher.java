package com.example.questionnaire.warehouse;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * Publishes the response schema to Data Steward (project {@code surveys}). The Data Steward API is not
 * specified anywhere this repo can see, so the request below is ASSUMED:
 * {@code PUT <url>/api/projects/<project>/schemas/survey-response} with a JSON body
 * {@code {"name","version","format":"json-schema","schema":{...}}} and a bearer token. It lives in this one
 * class so it can be adjusted. Off unless app.datasteward.url and token-file are both set.
 */
@Component
@ConfigurationProperties(prefix = "app.datasteward")
public class DataStewardPublisher {

    private String url = "";
    private String tokenFile = "";
    private String project = "surveys";
    private int timeoutMillis = 10000;

    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url == null ? "" : url.trim().replaceAll("/+$", ""); }
    public String getTokenFile() { return tokenFile; }
    public void setTokenFile(String tokenFile) { this.tokenFile = tokenFile == null ? "" : tokenFile.trim(); }
    public String getProject() { return project; }
    public void setProject(String project) { this.project = project; }
    public int getTimeoutMillis() { return timeoutMillis; }
    public void setTimeoutMillis(int timeoutMillis) { this.timeoutMillis = timeoutMillis; }

    public boolean configured() {
        return !url.isEmpty() && !tokenFile.isEmpty();
    }

    /** The outcome of a publish: the HTTP status Data Steward answered and its body. */
    public record Result(int status, String body) {
        public boolean ok() { return status >= 200 && status < 300; }
    }

    /** Sends the schema; throws IllegalStateException when unconfigured, IOException when Data Steward cannot be reached. */
    public Result publish() throws IOException, InterruptedException {
        return publish(ResponseContract.SCHEMA_ID);
    }

    /** Same, with the schema's {@code $id} set to the URI events carry as {@code dataschema}. */
    public Result publish(String schemaId) throws IOException, InterruptedException {
        if (!configured()) {
            throw new IllegalStateException("Data Steward is not configured (DATASTEWARD_URL, DATASTEWARD_TOKEN_FILE)");
        }
        String token = Files.readString(Path.of(tokenFile), StandardCharsets.UTF_8).trim();
        String body = "{\"name\":\"survey-response\",\"version\":1,\"format\":\"json-schema\",\"schema\":" + ResponseContract.schemaJson(schemaId).strip() + "}";
        HttpRequest req = HttpRequest.newBuilder(URI.create(url + "/api/projects/" + project + "/schemas/survey-response"))
                .timeout(Duration.ofMillis(timeoutMillis))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token)
                .PUT(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(timeoutMillis)).followRedirects(HttpClient.Redirect.NEVER).build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        return new Result(resp.statusCode(), resp.body() == null ? "" : resp.body());
    }
}
