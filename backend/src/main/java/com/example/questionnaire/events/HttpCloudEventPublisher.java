package com.example.questionnaire.events;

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
 * POSTs the event as a structured-mode CloudEvent ({@code application/cloudevents+json}) to the ingress,
 * with a bearer token read from a file on every send and the event id as Idempotency-Key. A 2xx is an
 * acknowledgement; redirects are not followed.
 */
public class HttpCloudEventPublisher implements EventPublisher {

    private final URI url;
    private final String tokenFile;
    private final Duration timeout;
    private final HttpClient http;

    public HttpCloudEventPublisher(String url, String tokenFile, int timeoutMillis) {
        this.url = URI.create(url);
        this.tokenFile = tokenFile == null ? "" : tokenFile;
        this.timeout = Duration.ofMillis(timeoutMillis);
        this.http = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public void publish(EventOutbox e) throws IOException, InterruptedException {
        HttpRequest.Builder req = HttpRequest.newBuilder(url).timeout(timeout)
                .header("Content-Type", "application/cloudevents+json; charset=utf-8")
                .header("User-Agent", "questionnaire-events/1")
                .header("Idempotency-Key", e.getEventId())
                .POST(HttpRequest.BodyPublishers.ofString(e.getPayload(), StandardCharsets.UTF_8));
        if (!tokenFile.isEmpty()) {
            String token = Files.readString(Path.of(tokenFile), StandardCharsets.UTF_8).trim();
            if (!token.isEmpty()) {
                req.header("Authorization", "Bearer " + token);
            }
        }
        HttpResponse<String> resp = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        int code = resp.statusCode();
        if (code < 200 || code >= 300) {
            String body = resp.body() == null ? "" : resp.body().strip();
            throw new IOException("HTTP " + code + (body.isEmpty() ? "" : ": " + (body.length() > 200 ? body.substring(0, 200) : body)));
        }
    }
}
