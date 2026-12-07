package com.example.questionnaire.contract;

import com.example.questionnaire.warehouse.DataStewardPublisher;
import com.example.questionnaire.warehouse.ResponseContract;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DataStewardPublisherTest {
    private final String tokenValue = java.util.UUID.randomUUID().toString();

    HttpServer server;
    final AtomicInteger status = new AtomicInteger(200);
    final List<String[]> requests = new ArrayList<>();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            requests.add(new String[]{ex.getRequestMethod(), ex.getRequestURI().getPath(), ex.getRequestHeaders().getFirst("Authorization"),
                    new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)});
            byte[] b = "{\"error\":\"nope\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status.get(), b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void nothingIsSentWhenUnconfigured() {
        DataStewardPublisher p = new DataStewardPublisher();
        assertThat(p.configured()).isFalse();
        assertThatThrownBy(p::publish).isInstanceOf(IllegalStateException.class);
        assertThat(requests).isEmpty();
    }

    @Test
    void whenConfiguredItPutsTheSchemaToTheSurveysProjectWithTheBearerToken(@TempDir Path dir) throws Exception {
        Path token = dir.resolve("token");
        Files.writeString(token, tokenValue + "\n");
        DataStewardPublisher p = new DataStewardPublisher();
        p.setUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        p.setTokenFile(token.toString());
        assertThat(p.publish().ok()).isTrue();
        assertThat(requests).hasSize(1);
        assertThat(requests.get(0)[0]).isEqualTo("PUT");
        assertThat(requests.get(0)[1]).isEqualTo("/api/projects/surveys/schemas/survey-response");
        assertThat(requests.get(0)[2]).isEqualTo("Bearer " + tokenValue);
        JsonNode body = new ObjectMapper().readTree(requests.get(0)[3]);
        assertThat(body.get("schema").get("$id").asText()).isEqualTo(ResponseContract.SCHEMA_ID);
        assertThat(body.at("/schema/properties/respondentId/x-pii").asText()).isEqualTo("pseudonymous-identifier");
    }

    @Test
    void aClientErrorIsReportedNotThrown(@TempDir Path dir) throws Exception {
        Path token = dir.resolve("token");
        Files.writeString(token, "t");
        status.set(403);
        DataStewardPublisher p = new DataStewardPublisher();
        p.setUrl("http://127.0.0.1:" + server.getAddress().getPort());
        p.setTokenFile(token.toString());
        DataStewardPublisher.Result r = p.publish();
        assertThat(r.ok()).isFalse();
        assertThat(r.status()).isEqualTo(403);
    }
}
