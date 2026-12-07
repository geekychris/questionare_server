package com.example.questionnaire.events;

import com.example.questionnaire.webhook.WebhookSchemaFix;
import jakarta.persistence.*;

import java.time.LocalDateTime;

/** One CloudEvent waiting to be published (and read by the warehouse sink). Written in the response's transaction. */
@Entity
@Table(name = "event_outbox", indexes = {
        @Index(name = "idx_outbox_due", columnList = "status,next_attempt_at"),
        @Index(name = "idx_outbox_submission", columnList = "submission_id")},
        uniqueConstraints = @UniqueConstraint(name = "uq_outbox_event_id", columnNames = "event_id"))
public class EventOutbox {

    /** UNPUBLISHED: stored for the sink, no bus configured. */
    public enum Status { PENDING, SENT, FAILED, UNPUBLISHED }

    /** Total order of events; the sink's checkpoint is a seq. */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long seq;

    @Column(name = "event_id", nullable = false, length = 36)
    private String eventId;

    @Column(nullable = false, length = 64)
    private String type;

    @Column(nullable = false, length = 128)
    private String subject;

    @Column(name = "campaign_id", nullable = false)
    private Long campaignId;

    @Column(name = "submission_id", nullable = false, length = 128)
    private String submissionId;

    @Column(nullable = false)
    private int revision = 1;

    /** The full CloudEvents JSON envelope (structured mode). MEDIUMTEXT on MySQL, see {@link OutboxSchemaFix}. */
    @Lob
    @Column(nullable = false, length = WebhookSchemaFix.PAYLOAD_LENGTH)
    private String payload;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.PENDING;

    private int attempts;

    @Column(name = "last_error", length = 512)
    private String lastError;

    @Column(name = "next_attempt_at")
    private LocalDateTime nextAttemptAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "sent_at")
    private LocalDateTime sentAt;

    public Long getSeq() { return seq; }
    public String getEventId() { return eventId; }
    public void setEventId(String eventId) { this.eventId = eventId; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getSubject() { return subject; }
    public void setSubject(String subject) { this.subject = subject; }
    public Long getCampaignId() { return campaignId; }
    public void setCampaignId(Long campaignId) { this.campaignId = campaignId; }
    public String getSubmissionId() { return submissionId; }
    public void setSubmissionId(String submissionId) { this.submissionId = submissionId; }
    public int getRevision() { return revision; }
    public void setRevision(int revision) { this.revision = revision; }
    public String getPayload() { return payload; }
    public void setPayload(String payload) { this.payload = payload; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public int getAttempts() { return attempts; }
    public void setAttempts(int attempts) { this.attempts = attempts; }
    public String getLastError() { return lastError; }
    public void setLastError(String lastError) { this.lastError = lastError; }
    public LocalDateTime getNextAttemptAt() { return nextAttemptAt; }
    public void setNextAttemptAt(LocalDateTime nextAttemptAt) { this.nextAttemptAt = nextAttemptAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getSentAt() { return sentAt; }
    public void setSentAt(LocalDateTime sentAt) { this.sentAt = sentAt; }
}
