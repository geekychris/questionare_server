package com.example.questionnaire.events;

import com.example.questionnaire.support.TestData;
import com.example.questionnaire.warehouse.WarehouseCheckpointRepository;
import com.example.questionnaire.warehouse.WarehouseProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** Outbox delivery and retry against a stub HTTP ingress. */
@SpringBootTest
@TestPropertySource(properties = {"app.events.enabled=true", "app.pseudonym.salt=test-salt-for-events"})
class EventDispatcherTest {
    private final String tokenValue = java.util.UUID.randomUUID().toString();

    record Seen(String contentType, String idempotencyKey, String authorization, String body) { }

    @Autowired EventOutboxRepository outbox;
    @Autowired WarehouseCheckpointRepository checkpoints;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    HttpServer server;
    final AtomicInteger status = new AtomicInteger(202);
    final List<Seen> seen = new CopyOnWriteArrayList<>();
    Path tokenFile;

    @BeforeEach
    void start() throws Exception {
        TestData.clean(jdbc);
        tokenFile = Files.createTempFile("ingress", ".token");
        Files.writeString(tokenFile, tokenValue + "\n");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ingest", ex -> {
            seen.add(new Seen(ex.getRequestHeaders().getFirst("Content-Type"), ex.getRequestHeaders().getFirst("Idempotency-Key"),
                    ex.getRequestHeaders().getFirst("Authorization"), new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            int code = status.get();
            if (code == 302) {
                ex.getResponseHeaders().add("Location", "http://127.0.0.1:1/elsewhere");
            }
            ex.sendResponseHeaders(code, -1);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/ingest";
    }

    EventDispatcher dispatcher(String url, int maxAttempts) {
        EventProperties p = new EventProperties();
        p.setEnabled(true);
        p.setUrl(url);
        p.setMaxAttempts(maxAttempts);
        p.setTimeoutMillis(2000);
        return new EventDispatcher(outbox, new HttpCloudEventPublisher(url, tokenFile.toString(), 2000), p, new WarehouseProperties(), checkpoints);
    }

    EventOutbox row(String submission) throws Exception {
        EventOutbox e = new EventOutbox();
        e.setEventId(ResponseEventFactory.eventId(submission, 1));
        e.setType(ResponseEventFactory.TYPE);
        e.setSubject(submission);
        e.setCampaignId(1L);
        e.setSubmissionId(submission);
        e.setPayload("{\"specversion\":\"1.0\",\"id\":\"" + e.getEventId() + "\",\"type\":\"survey.response.submitted\",\"source\":\"/surveys/1\","
                + "\"subject\":\"" + submission + "\",\"datacontenttype\":\"application/json\",\"data\":{\"responseId\":\"" + submission + "\"}}");
        return outbox.save(e);
    }

    @Test
    void aTwoHundredMarksSentAndSendsTheStructuredEventWithItsIdempotencyKey() throws Exception {
        EventOutbox e = row("sub-1");
        dispatcher(url(), 5).deliverDue();
        EventOutbox after = outbox.findById(e.getSeq()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(EventOutbox.Status.SENT);
        assertThat(after.getSentAt()).isNotNull();
        assertThat(seen).hasSize(1);
        assertThat(seen.get(0).idempotencyKey()).isEqualTo(e.getEventId());
        assertThat(seen.get(0).contentType()).startsWith("application/cloudevents+json");
        assertThat(seen.get(0).authorization()).isEqualTo("Bearer " + tokenValue);
        JsonNode body = json.readTree(seen.get(0).body());
        assertThat(body.get("specversion").asText()).isEqualTo("1.0");
        assertThat(body.get("id").asText()).isEqualTo(e.getEventId());
    }

    @Test
    void aFailureLeavesTheRowPendingWithBackoffAndNothingIsLost() throws Exception {
        EventOutbox e = row("sub-2");
        status.set(500);
        EventDispatcher d = dispatcher(url(), 5);
        d.deliverDue();
        EventOutbox first = outbox.findById(e.getSeq()).orElseThrow();
        assertThat(first.getStatus()).isEqualTo(EventOutbox.Status.PENDING);
        assertThat(first.getAttempts()).isEqualTo(1);
        assertThat(first.getLastError()).contains("HTTP 500");
        assertThat(Duration.between(LocalDateTime.now(), first.getNextAttemptAt()).toSeconds()).isBetween(5L, 10L);
        d.deliverDue(); // not due yet: nothing is sent
        assertThat(seen).hasSize(1);

        d.attempt(first);
        EventOutbox second = outbox.findById(e.getSeq()).orElseThrow();
        assertThat(second.getAttempts()).isEqualTo(2);
        assertThat(Duration.between(LocalDateTime.now(), second.getNextAttemptAt()).toSeconds()).isBetween(50L, 60L); // 10 s, then 60 s

        status.set(202); // the bus recovers
        d.attempt(second);
        assertThat(outbox.findById(e.getSeq()).orElseThrow().getStatus()).isEqualTo(EventOutbox.Status.SENT);
    }

    @Test
    void connectionRefusedKeepsTheRowAndTooManyFailuresMarkItFailedUntilRequeued() throws Exception {
        EventOutbox e = row("sub-3");
        int port;
        try (var s = new java.net.ServerSocket(0)) {
            port = s.getLocalPort();
        }
        EventDispatcher down = dispatcher("http://127.0.0.1:" + port + "/ingest", 2);
        down.attempt(outbox.findById(e.getSeq()).orElseThrow());
        assertThat(outbox.findById(e.getSeq()).orElseThrow().getStatus()).isEqualTo(EventOutbox.Status.PENDING);
        down.attempt(outbox.findById(e.getSeq()).orElseThrow());
        EventOutbox failed = outbox.findById(e.getSeq()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(EventOutbox.Status.FAILED);
        assertThat(failed.getAttempts()).isEqualTo(2);
        assertThat(outbox.findById(e.getSeq())).isPresent(); // never deleted while the bus is down

        assertThat(outbox.requeueFailed()).isEqualTo(1);
        EventDispatcher up = dispatcher(url(), 2);
        up.deliverDue();
        assertThat(outbox.findById(e.getSeq()).orElseThrow().getStatus()).isEqualTo(EventOutbox.Status.SENT);
    }

    @Test
    void redirectsAreNotFollowed() throws Exception {
        EventOutbox e = row("sub-4");
        status.set(302);
        dispatcher(url(), 5).deliverDue();
        assertThat(seen).hasSize(1);
        EventOutbox after = outbox.findById(e.getSeq()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(EventOutbox.Status.PENDING);
        assertThat(after.getLastError()).contains("HTTP 302");
    }

    @Test
    void sentRowsAreOnlyPurgedAfterRetentionAndAfterTheSinkHasReadThem() throws Exception {
        EventOutbox e = row("sub-5");
        e.setStatus(EventOutbox.Status.SENT);
        e.setSentAt(LocalDateTime.now().minusDays(30));
        outbox.save(e);
        // not read by the sink yet (checkpoint 0): kept
        assertThat(outbox.purgeDone(LocalDateTime.now().minusDays(14), 0L)).isZero();
        assertThat(outbox.purgeDone(LocalDateTime.now().minusDays(14), e.getSeq())).isEqualTo(1);
    }

    @Test
    void unpublishedRowsAreAlsoPurgedOnceTheSinkHasReadThem() throws Exception {
        EventOutbox e = row("sub-6");
        e.setStatus(EventOutbox.Status.UNPUBLISHED);
        e.setCreatedAt(LocalDateTime.now().minusDays(30));
        outbox.save(e);
        assertThat(outbox.purgeDone(LocalDateTime.now().minusDays(14), 0L)).isZero();
        assertThat(outbox.purgeDone(LocalDateTime.now().minusDays(14), e.getSeq())).isEqualTo(1);
    }
}
