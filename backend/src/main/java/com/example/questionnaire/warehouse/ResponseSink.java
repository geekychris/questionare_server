package com.example.questionnaire.warehouse;

import com.example.questionnaire.events.EventOutbox;
import com.example.questionnaire.events.EventOutboxRepository;
import com.example.questionnaire.warehouse.LakeWriter.AnswerRow;
import com.example.questionnaire.warehouse.LakeWriter.ResponseRow;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Moves response events from the outbox into the warehouse, in batches, after a checkpoint (the highest
 * outbox seq already loaded; stored in the app database). Everything it writes is idempotent, so a crash
 * before the checkpoint moves just replays the batch to the same final state:
 * duplicate event ids are dropped, a response keeps its highest revision, and an edited response's answers
 * are replaced, not appended to.
 */
@Component
public class ResponseSink {

    private static final Logger log = LoggerFactory.getLogger(ResponseSink.class);

    private final EventOutboxRepository outbox;
    private final WarehouseCheckpointRepository checkpoints;
    private final ObjectMapper json;
    private final WarehouseProperties props;

    public ResponseSink(EventOutboxRepository outbox, WarehouseCheckpointRepository checkpoints, ObjectMapper json,
                        WarehouseProperties props) {
        this.outbox = outbox;
        this.checkpoints = checkpoints;
        this.json = json;
        this.props = props;
    }

    /** Loads batches until the outbox is drained or {@code maxBatches} have run; returns the events read. */
    public int drain(LakeWriter lake, int maxBatches) {
        int total = 0;
        for (int i = 0; i < maxBatches; i++) {
            int n = loadBatch(lake);
            if (n == 0) {
                break;
            }
            total += n;
        }
        return total;
    }

    /** One batch; returns how many outbox rows it consumed (0 = nothing new). */
    public int loadBatch(LakeWriter lake) {
        long from = checkpoints.findById(WarehouseCheckpoint.OUTBOX).map(WarehouseCheckpoint::getSeq).orElse(0L);
        List<EventOutbox> batch = outbox.findBySeqGreaterThanAndCreatedAtBeforeOrderBySeq(from,
                java.time.LocalDateTime.now().minusSeconds(props.getLagSeconds()), PageRequest.of(0, props.getBatchSize()));
        if (batch.isEmpty()) {
            return 0;
        }
        // Dedupe by event id, then keep the highest revision per response.
        Set<String> seenEvents = new HashSet<>();
        Map<String, EventOutbox> latest = new LinkedHashMap<>();
        for (EventOutbox e : batch) {
            if (!seenEvents.add(e.getEventId())) {
                continue;
            }
            EventOutbox cur = latest.get(e.getSubmissionId());
            if (cur == null || e.getRevision() > cur.getRevision()) {
                latest.put(e.getSubmissionId(), e);
            }
        }
        // A response already loaded at a higher revision is left alone (an older event arrived late, e.g. a backfill).
        Map<String, Integer> loaded = lake.revisions(latest.keySet());
        List<ResponseRow> responses = new ArrayList<>();
        List<AnswerRow> answers = new ArrayList<>();
        List<String> replace = new ArrayList<>();
        for (EventOutbox e : latest.values()) {
            Integer have = loaded.get(e.getSubmissionId());
            if (have != null && have > e.getRevision()) {
                continue;
            }
            JsonNode data = parse(e).get("data");
            responses.add(response(e, data));
            replace.add(e.getSubmissionId());
            answers.addAll(answers(e, data));
        }
        if (!responses.isEmpty()) {
            lake.upsertResponses(responses);
            lake.replaceAnswers(replace, answers);
        }
        long last = batch.get(batch.size() - 1).getSeq();
        checkpoints.save(checkpoints.findById(WarehouseCheckpoint.OUTBOX)
                .map(c -> { c.setSeq(last); return c; }).orElseGet(() -> new WarehouseCheckpoint(WarehouseCheckpoint.OUTBOX, last)));
        log.info("warehouse: loaded {} events (seq {}..{}), {} responses", batch.size(), from + 1, last, responses.size());
        return batch.size();
    }

    private JsonNode parse(EventOutbox e) {
        try {
            return json.readTree(e.getPayload());
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("outbox event " + e.getEventId() + " is not JSON", ex);
        }
    }

    private static ResponseRow response(EventOutbox e, JsonNode d) {
        Map<String, String> attrs = new LinkedHashMap<>();
        d.path("attributes").fields().forEachRemaining(f -> attrs.put(f.getKey(), f.getValue().isNull() ? null : f.getValue().asText()));
        return new ResponseRow(e.getSubmissionId(), d.path("campaignId").asLong(e.getCampaignId()), d.path("surveyId").asLong(),
                d.path("surveyVersion").asInt(), text(d, "respondentId"), time(d, "submittedAt"), time(d, "editedAt"),
                e.getRevision(), attrs, e.getEventId());
    }

    private static List<AnswerRow> answers(EventOutbox e, JsonNode d) {
        List<AnswerRow> out = new ArrayList<>();
        long campaign = d.path("campaignId").asLong(e.getCampaignId());
        long survey = d.path("surveyId").asLong();
        int version = d.path("surveyVersion").asInt();
        for (JsonNode a : d.path("answerRows")) {
            out.add(new AnswerRow(e.getSubmissionId(), campaign, survey, version, text(a, "question"), text(a, "questionType"),
                    text(a, "value"), a.hasNonNull("valueNumber") ? a.get("valueNumber").asDouble() : null, text(a, "valueChoice")));
        }
        return out;
    }

    private static String text(JsonNode n, String f) {
        return n.hasNonNull(f) ? n.get(f).asText() : null;
    }

    private static OffsetDateTime time(JsonNode n, String f) {
        return n.hasNonNull(f) ? OffsetDateTime.parse(n.get(f).asText()) : null;
    }
}
