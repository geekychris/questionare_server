package com.example.questionnaire.warehouse;

import com.example.questionnaire.events.EventOutbox;
import com.example.questionnaire.events.EventOutboxRepository;
import com.example.questionnaire.events.ResponseEventFactory;
import com.example.questionnaire.support.TestData;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@TestPropertySource(properties = {"app.events.enabled=true", "app.pseudonym.salt=test-salt-for-events"})
class ResponseSinkIdempotencyTest {

    @Autowired EventOutboxRepository outbox;
    @Autowired WarehouseCheckpointRepository checkpoints;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    WarehouseProperties props;
    ResponseSink sink;

    @BeforeEach
    void clean() {
        TestData.clean(jdbc);
        props = new WarehouseProperties();
        props.setLagSeconds(0);
        sink = new ResponseSink(outbox, checkpoints, json, props);
    }

    /** An outbox row the way OutboxService writes one. */
    EventOutbox event(String response, int revision, String... qa) throws Exception {
        StringBuilder rows = new StringBuilder();
        StringBuilder answers = new StringBuilder();
        for (int i = 0; i < qa.length; i += 2) {
            boolean num = qa[i + 1].matches("\\d+");
            rows.append(i > 0 ? "," : "").append("{\"question\":\"").append(qa[i]).append("\",\"questionType\":\"").append(num ? "NPS" : "SHORT_TEXT")
                    .append("\",\"value\":\"").append(qa[i + 1]).append("\",\"valueNumber\":").append(num ? qa[i + 1] : "null").append(",\"valueChoice\":null}");
            answers.append(i > 0 ? "," : "").append("\"").append(qa[i]).append("\":\"").append(qa[i + 1]).append("\"");
        }
        EventOutbox e = new EventOutbox();
        e.setEventId(ResponseEventFactory.eventId(response, revision));
        e.setType(ResponseEventFactory.TYPE);
        e.setSubject(response);
        e.setCampaignId(5L);
        e.setSubmissionId(response);
        e.setRevision(revision);
        e.setStatus(EventOutbox.Status.UNPUBLISHED);
        e.setPayload("{\"specversion\":\"1.0\",\"id\":\"" + e.getEventId() + "\",\"data\":{\"responseId\":\"" + response + "\",\"surveyId\":3,\"surveyVersion\":1,"
                + "\"campaignId\":5,\"respondentId\":\"p-abc\",\"submittedAt\":\"2026-12-01T10:00:00Z\",\"editedAt\":null,\"revision\":" + revision
                + ",\"attributes\":{\"segment\":\"beta\"},\"answers\":{" + answers + "},\"answerRows\":[" + rows + "]}}");
        return outbox.save(e);
    }

    @Test
    void runningTheSinkTwiceWritesNothingTheSecondTime() throws Exception {
        event("a", 1, "nps", "9", "why", "good");
        event("b", 1, "nps", "3");
        InMemoryLake lake = new InMemoryLake();
        assertThat(sink.drain(lake, 10)).isEqualTo(2);
        assertThat(lake.responses).hasSize(2);
        assertThat(lake.answers).hasSize(3);
        assertThat(lake.responses.get("a").attributes()).containsEntry("segment", "beta");
        assertThat(lake.responses.get("a").respondentId()).isEqualTo("p-abc");
        int writes = lake.writes;
        assertThat(sink.drain(lake, 10)).isZero();
        assertThat(lake.writes).isEqualTo(writes);
        assertThat(checkpoints.findById(WarehouseCheckpoint.OUTBOX).orElseThrow().getSeq())
                .isEqualTo(outbox.findAll().stream().mapToLong(EventOutbox::getSeq).max().orElseThrow());
    }

    @Test
    void aDuplicateEventIdCannotEvenBeStoredSoItIsAppliedOnce() throws Exception {
        EventOutbox e = event("a", 1, "nps", "9");
        EventOutbox dup = new EventOutbox();
        dup.setEventId(e.getEventId());
        dup.setType(e.getType());
        dup.setSubject("a");
        dup.setCampaignId(5L);
        dup.setSubmissionId("a");
        dup.setPayload(e.getPayload());
        assertThatThrownBy(() -> outbox.saveAndFlush(dup)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aCrashBeforeTheCheckpointReplaysTheBatchToTheSameRows() throws Exception {
        event("a", 1, "nps", "9", "why", "good");
        event("b", 1, "nps", "3");
        InMemoryLake crashing = new InMemoryLake();
        crashing.failOnReplaceAnswers = new IllegalStateException("trino went away");
        assertThatThrownBy(() -> sink.drain(crashing, 10)).hasMessage("trino went away");
        assertThat(checkpoints.findById(WarehouseCheckpoint.OUTBOX)).isEmpty(); // not advanced
        assertThat(crashing.responses).hasSize(2); // the responses were written, their answers were not

        crashing.failOnReplaceAnswers = null;
        sink.drain(crashing, 10); // replays the same batch on the same lake

        InMemoryLake clean = new InMemoryLake();
        checkpoints.deleteAll();
        sink.drain(clean, 10);
        assertThat(crashing.responses).isEqualTo(clean.responses);
        assertThat(crashing.answers).containsExactlyInAnyOrderElementsOf(clean.answers);
    }

    @Test
    void anOlderRevisionArrivingAfterANewerOneDoesNotOverwriteIt() throws Exception {
        props.setBatchSize(1);
        event("a", 2, "nps", "10");
        event("a", 1, "nps", "2"); // e.g. a backfill that ran after the edit
        InMemoryLake lake = new InMemoryLake();
        sink.drain(lake, 10);
        assertThat(lake.responses.get("a").revision()).isEqualTo(2);
        assertThat(lake.answersOf("a")).containsEntry("nps", "10");
        assertThat(checkpoints.findById(WarehouseCheckpoint.OUTBOX).orElseThrow().getSeq())
                .isEqualTo(outbox.findAll().stream().mapToLong(EventOutbox::getSeq).max().orElseThrow());
    }

    @Test
    void anEditedResponseReplacesItsAnswersAndDropsOnesThatWereRemoved() throws Exception {
        props.setBatchSize(1);
        event("a", 1, "nps", "4", "why", "meh");
        InMemoryLake lake = new InMemoryLake();
        sink.drain(lake, 10);
        assertThat(lake.answersOf("a")).containsKeys("nps", "why");
        event("a", 2, "nps", "9");
        sink.drain(lake, 10);
        assertThat(lake.responses.get("a").revision()).isEqualTo(2);
        assertThat(lake.answersOf("a")).containsOnlyKeys("nps").containsEntry("nps", "9");
        assertThat(lake.answers).hasSize(1);
    }

    @Test
    void withinOneBatchOnlyTheHighestRevisionIsWritten() throws Exception {
        event("a", 1, "nps", "4");
        event("a", 2, "nps", "9");
        InMemoryLake lake = new InMemoryLake();
        sink.drain(lake, 10);
        assertThat(lake.responses.get("a").revision()).isEqualTo(2);
        assertThat(lake.answers).extracting(LakeWriter.AnswerRow::value).containsExactly("9");
        assertThat(List.of(lake.responses.get("a").lastEventId())).containsExactly(ResponseEventFactory.eventId("a", 2));
    }
}
