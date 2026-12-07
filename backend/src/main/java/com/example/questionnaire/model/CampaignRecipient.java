package com.example.questionnaire.model;

import jakarta.persistence.*;

import java.time.LocalDateTime;

/**
 * One person a campaign was sent to: a snapshot of a list member taken when the campaign syncs its
 * list(s), so later list edits never rewrite history. Holds the progress (status), the saved draft
 * and the link to the submission. PII (email, name, attributes): owner and admin only.
 */
@Entity
@Table(name = "campaign_recipients",
        uniqueConstraints = @UniqueConstraint(name = "uk_campaign_recipient_email", columnNames = {"campaign_id", "email"}),
        indexes = @Index(name = "ix_campaign_recipient_status", columnList = "campaign_id,status"))
public class CampaignRecipient {

    public enum Status { PENDING, INVITED, STARTED, RESPONDED, OPTED_OUT, BOUNCED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "campaign_id", nullable = false)
    private Long campaignId;

    /** Lower-case. */
    @Column(nullable = false, length = 254)
    private String email;

    @Column(length = 120)
    private String name;

    /** JSON object text of the list member's attributes (segment, role, ...); null when none. */
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.LONG32VARCHAR)
    @Column(name = "attributes", length = 8000)
    private String attributes;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.PENDING;

    @Column(name = "invited_at")
    private LocalDateTime invitedAt;

    @Column(name = "reminder_count", nullable = false)
    @org.hibernate.annotations.ColumnDefault("0")
    private int reminderCount;

    @Column(name = "last_reminder_at")
    private LocalDateTime lastReminderAt;

    @Column(name = "responded_at")
    private LocalDateTime respondedAt;

    @Column(name = "submission_id", length = 128)
    private String submissionId;

    /** The saved partial answers (JSON, at most {@value #MAX_DRAFT} characters). */
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.LONG32VARCHAR)
    @Column(name = "draft_json", length = 65536)
    private String draftJson;

    @Column(name = "draft_saved_at")
    private LocalDateTime draftSavedAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    public static final int MAX_DRAFT = 64 * 1024;

    public Long getId() { return id; }
    public Long getCampaignId() { return campaignId; }
    public void setCampaignId(Long campaignId) { this.campaignId = campaignId; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getAttributes() { return attributes; }
    public void setAttributes(String attributes) { this.attributes = attributes; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public LocalDateTime getInvitedAt() { return invitedAt; }
    public void setInvitedAt(LocalDateTime invitedAt) { this.invitedAt = invitedAt; }
    public int getReminderCount() { return reminderCount; }
    public void setReminderCount(int reminderCount) { this.reminderCount = reminderCount; }
    public LocalDateTime getLastReminderAt() { return lastReminderAt; }
    public void setLastReminderAt(LocalDateTime lastReminderAt) { this.lastReminderAt = lastReminderAt; }
    public LocalDateTime getRespondedAt() { return respondedAt; }
    public void setRespondedAt(LocalDateTime respondedAt) { this.respondedAt = respondedAt; }
    public String getSubmissionId() { return submissionId; }
    public void setSubmissionId(String submissionId) { this.submissionId = submissionId; }
    public String getDraftJson() { return draftJson; }
    public void setDraftJson(String draftJson) { this.draftJson = draftJson; }
    public LocalDateTime getDraftSavedAt() { return draftSavedAt; }
    public void setDraftSavedAt(LocalDateTime draftSavedAt) { this.draftSavedAt = draftSavedAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
