package com.example.questionnaire.events;

import com.example.questionnaire.config.SchedulingConfig;
import com.example.questionnaire.warehouse.WarehouseCheckpointRepository;
import com.example.questionnaire.warehouse.WarehouseProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Publishes due outbox rows (modelled on the webhook dispatcher): success marks SENT; a failure keeps the
 * row PENDING with backoff, and after {@code maxAttempts} it becomes FAILED, where it waits for a requeue.
 * Nothing is deleted while the bus is down. Assumes one replica; two would only double-send, and the
 * receiver dedupes on the event id.
 */
@Component
public class EventDispatcher {

    private static final Logger log = LoggerFactory.getLogger(EventDispatcher.class);

    private final EventOutboxRepository outbox;
    private final EventPublisher publisher;
    private final EventProperties props;
    private final WarehouseProperties warehouse;
    private final WarehouseCheckpointRepository checkpoints;

    public EventDispatcher(EventOutboxRepository outbox, EventPublisher publisher, EventProperties props,
                           WarehouseProperties warehouse, WarehouseCheckpointRepository checkpoints) {
        this.outbox = outbox;
        this.publisher = publisher;
        this.props = props;
        this.warehouse = warehouse;
        this.checkpoints = checkpoints;
    }

    @Scheduled(scheduler = SchedulingConfig.EVENTS, fixedDelayString = "${app.events.poll-millis:2000}", initialDelay = 3000)
    public void deliverDue() {
        if (!props.isEnabled() || !publisher.configured()) {
            return;
        }
        for (EventOutbox e : outbox.findDue(EventOutbox.Status.PENDING, LocalDateTime.now(), PageRequest.of(0, props.getBatchSize()))) {
            attempt(e);
        }
    }

    /** One try at one event; saves the outcome. */
    void attempt(EventOutbox e) {
        String error = null;
        try {
            publisher.publish(e);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return;
        } catch (Exception ex) {
            error = ex.getClass().getSimpleName() + (ex.getMessage() == null ? "" : ": " + ex.getMessage());
        }
        LocalDateTime now = LocalDateTime.now();
        e.setAttempts(e.getAttempts() + 1);
        if (error == null) {
            e.setStatus(EventOutbox.Status.SENT);
            e.setSentAt(now);
            e.setLastError(null);
            e.setNextAttemptAt(null);
        } else {
            e.setLastError(error.length() > 500 ? error.substring(0, 500) + "…" : error);
            if (e.getAttempts() >= props.getMaxAttempts()) {
                e.setStatus(EventOutbox.Status.FAILED);
                e.setNextAttemptAt(null);
                log.warn("events: {} (submission {}) failed after {} tries: {}", e.getEventId(), e.getSubmissionId(), e.getAttempts(), e.getLastError());
            } else {
                e.setNextAttemptAt(now.plus(backoff(e.getAttempts())));
            }
        }
        outbox.save(e);
    }

    /** Same curve as webhooks: 10 s, 1 min, 5 min, then 30 min. */
    static Duration backoff(int attempt) {
        return switch (attempt) {
            case 1 -> Duration.ofSeconds(10);
            case 2 -> Duration.ofSeconds(60);
            case 3 -> Duration.ofMinutes(5);
            default -> Duration.ofMinutes(30);
        };
    }

    /** Deletes SENT (and, in warehouse-only mode, UNPUBLISHED) rows past retention, but only those the warehouse sink has already read (or when it is off). */
    @Scheduled(scheduler = SchedulingConfig.EVENTS, fixedDelay = 3_600_000, initialDelay = 60_000)
    @Transactional
    public void purge() {
        if (!props.isEnabled() && !warehouse.enabled()) {
            return;
        }
        Long maxSeq = null;
        if (warehouse.enabled()) {
            maxSeq = checkpoints.findById(com.example.questionnaire.warehouse.WarehouseCheckpoint.OUTBOX).map(c -> c.getSeq()).orElse(0L);
        }
        int n = outbox.purgeDone(LocalDateTime.now().minusDays(props.getRetentionDays()), maxSeq);
        if (n > 0) {
            log.info("events: purged {} sent outbox rows", n);
        }
    }

    /** Counts by status for the admin endpoint. */
    public java.util.Map<String, Object> status() {
        java.util.Map<String, Object> out = new java.util.LinkedHashMap<>();
        for (EventOutbox.Status s : EventOutbox.Status.values()) {
            out.put(s.name().toLowerCase(), outbox.countByStatus(s));
        }
        LocalDateTime oldest = outbox.oldest(EventOutbox.Status.PENDING);
        out.put("oldestPendingSeconds", oldest == null ? null : Duration.between(oldest, LocalDateTime.now()).toSeconds());
        out.put("enabled", props.isEnabled());
        out.put("busConfigured", props.busConfigured());
        return out;
    }

}
