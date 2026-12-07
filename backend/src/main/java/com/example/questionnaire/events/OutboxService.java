package com.example.questionnaire.events;

import com.example.questionnaire.model.Campaign;
import com.example.questionnaire.model.CampaignRecipient;
import com.example.questionnaire.model.UserResponse;
import com.example.questionnaire.lists.RecipientListService;
import com.example.questionnaire.repository.CampaignRecipientRepository;
import com.example.questionnaire.repository.UserResponseRepository;
import com.example.questionnaire.warehouse.WarehouseProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Records a response event in the outbox, in the caller's transaction, so a stored response always has
 * its event and a bus outage loses nothing. A failure to build the event is logged and counted and
 * never blocks the respondent; {@code POST /api/admin/events/backfill} recovers it.
 */
@Service
public class OutboxService {

    private static final Logger log = LoggerFactory.getLogger(OutboxService.class);

    private final EventOutboxRepository outbox;
    private final ResponseEventFactory factory;
    private final EventProperties props;
    private final WarehouseProperties warehouse;
    private final Pseudonymizer pseudonyms;
    private final CampaignRecipientRepository recipients;
    private final UserResponseRepository responses;
    private final AtomicLong buildFailures = new AtomicLong();

    public OutboxService(EventOutboxRepository outbox, ResponseEventFactory factory, EventProperties props,
                         WarehouseProperties warehouse, Pseudonymizer pseudonyms, CampaignRecipientRepository recipients,
                         UserResponseRepository responses) {
        this.responses = responses;
        this.outbox = outbox;
        this.factory = factory;
        this.props = props;
        this.warehouse = warehouse;
        this.pseudonyms = pseudonyms;
        this.recipients = recipients;
    }

    /** Whether events are recorded at all: when publishing is on or the warehouse sink reads the outbox. */
    public boolean recording() {
        return props.isEnabled() || warehouse.enabled();
    }

    public long buildFailures() {
        return buildFailures.get();
    }

    /**
     * Records the event for a stored submission. {@code respondentId} is the stored raw id ("user:&lt;sub&gt;",
     * "anon:..." or "rcpt:&lt;id&gt;"); {@code edit} adds a revision to an earlier event.
     * Returns the new row, or null when nothing was recorded.
     */
    @Transactional
    public EventOutbox record(Campaign c, String submissionId, List<UserResponse> rows, String respondentId,
                              Long recipientId, boolean edit) {
        if (!recording()) {
            return null;
        }
        int revision = edit ? Math.max(1, outbox.maxRevision(submissionId)) + 1 : 1;
        return store(c, submissionId, rows, respondentId, recipientId, revision, edit);
    }

    /** Enqueues the event of an existing submission (revision 1) unless it has one; used by backfill. True when one was added. */
    @Transactional
    public boolean backfill(String submissionId) {
        List<UserResponse> rows = responses.findBySubmissionId(submissionId);
        if (rows.isEmpty() || outbox.maxRevision(submissionId) > 0) {
            return false;
        }
        UserResponse first = rows.get(0);
        if (first.getCampaign() == null) {
            return false;
        }
        return store(first.getCampaign(), submissionId, rows, first.getUserId(), first.getRecipientId(), 1, false) != null;
    }

    private EventOutbox store(Campaign c, String submissionId, List<UserResponse> rows, String respondentId,
                              Long recipientId, int revision, boolean edit) {
        String eventId = ResponseEventFactory.eventId(submissionId, revision);
        if (outbox.existsByEventId(eventId)) {
            return null;
        }
        UserResponse first = rows.stream().min(Comparator.comparing(UserResponse::getId)).orElseThrow();
        LocalDateTime edited = rows.stream().map(UserResponse::getUpdatedAt).filter(java.util.Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(null);
        Map<String, String> attributes = Map.of();
        if (c.isCarryAttributes() && recipientId != null) {
            attributes = recipients.findById(recipientId).map(CampaignRecipient::getAttributes)
                    .map(RecipientListService::readAttrs).orElse(Map.of());
        }
        ResponseEventFactory.Built b;
        try {
            b = factory.build(new ResponseEventFactory.Input(c, submissionId, rows, revision,
                    pseudonym(c, respondentId, recipientId), first.getSubmissionDate(), edited, attributes));
        } catch (RuntimeException e) {
            // Only building is guarded: a persistence error below must not be swallowed inside the caller's
            // transaction (it would mark it rollback-only and lose the respondent's answers).
            buildFailures.incrementAndGet();
            log.warn("events: could not build the event for submission {}: {} (backfill recovers it)", submissionId, e.toString());
            return null;
        }
        EventOutbox row = new EventOutbox();
        row.setEventId(b.eventId());
        row.setType(b.type());
        row.setSubject(b.subject());
        row.setCampaignId(b.campaignId());
        row.setSubmissionId(b.submissionId());
        row.setRevision(b.revision());
        row.setPayload(b.envelopeJson());
        row.setStatus(props.isEnabled() && props.busConfigured() ? EventOutbox.Status.PENDING : EventOutbox.Status.UNPUBLISHED);
        return outbox.save(row);
    }

    String pseudonym(Campaign c, String respondentId, Long recipientId) {
        if (recipientId != null) {
            return pseudonyms.recipient(c.getId(), recipientId);
        }
        if (respondentId != null && respondentId.startsWith("user:")) {
            return pseudonyms.user(c.getId(), respondentId.substring("user:".length()));
        }
        return null; // an anonymous open-link response has no identity at all
    }
}
