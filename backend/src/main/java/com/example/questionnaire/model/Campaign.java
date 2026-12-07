package com.example.questionnaire.model;

import jakarta.persistence.*;
import org.hibernate.annotations.ColumnDefault;

import java.time.LocalDateTime;

/**
 * A survey sent to people: one published {@link SurveyVersion} (pinned), a share link
 * {@code /r/<shareToken>}, an open/close window and optionally a recipient list to invite.
 * (Before SURVEY-2 "campaign" meant the survey definition; see docs/MIGRATION.md.)
 */
@Entity
@Table(name = "campaigns")
public class Campaign {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "survey_version_id", nullable = false)
    private SurveyVersion surveyVersion;

    @Column(name = "start_date")
    private LocalDateTime startDate;

    @Column(name = "end_date")
    private LocalDateTime endDate;

    private boolean active;

    /** Unguessable share token (128 random bits, base64url) for {@code /r/<shareToken>}. */
    @Column(name = "share_token", unique = true, length = 64)
    private String shareToken;

    /** When true, {@code /r/<token>} requires an OIDC login (any questionnaire role). */
    @Column(name = "require_login", nullable = false)
    @ColumnDefault("false")
    private boolean requireLogin;

    @Column(name = "owner_sub", length = 128)
    private String ownerSub;

    @Column(name = "owner_name", length = 128)
    private String ownerName;

    @Column(name = "webhook_url", length = 512)
    private String webhookUrl;

    /** Comma-separated events the webhook gets; null = response.created only. */
    @Column(name = "webhook_events", length = 128)
    private String webhookEvents;

    /** The recipient list this campaign is sent to (optional). */
    @Column(name = "recipient_list_id")
    private Long recipientListId;

    /** Invitation emails sent so far (for sent/responded tracking). */
    @Column(name = "invites_sent")
    private Integer invitesSent;

    @Column(name = "created_at")
    private LocalDateTime createdAt = LocalDateTime.now();

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    /** The campaign's name (kept as {@code getTitle} for mail and webhook code). */
    public String getTitle() { return name; }
    public SurveyVersion getSurveyVersion() { return surveyVersion; }
    public void setSurveyVersion(SurveyVersion surveyVersion) { this.surveyVersion = surveyVersion; }
    public LocalDateTime getStartDate() { return startDate; }
    public void setStartDate(LocalDateTime startDate) { this.startDate = startDate; }
    public LocalDateTime getEndDate() { return endDate; }
    public void setEndDate(LocalDateTime endDate) { this.endDate = endDate; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
    public String getShareToken() { return shareToken; }
    public void setShareToken(String shareToken) { this.shareToken = shareToken; }
    public boolean isRequireLogin() { return requireLogin; }
    public void setRequireLogin(boolean requireLogin) { this.requireLogin = requireLogin; }
    public String getOwnerSub() { return ownerSub; }
    public void setOwnerSub(String ownerSub) { this.ownerSub = ownerSub; }
    public String getOwnerName() { return ownerName; }
    public void setOwnerName(String ownerName) { this.ownerName = ownerName; }
    public String getWebhookUrl() { return webhookUrl; }
    public void setWebhookUrl(String webhookUrl) { this.webhookUrl = webhookUrl; }
    public String getWebhookEvents() { return webhookEvents; }
    public void setWebhookEvents(String webhookEvents) { this.webhookEvents = webhookEvents; }
    public Long getRecipientListId() { return recipientListId; }
    public void setRecipientListId(Long recipientListId) { this.recipientListId = recipientListId; }
    public int getInvitesSent() { return invitesSent == null ? 0 : invitesSent; }
    public void setInvitesSent(int invitesSent) { this.invitesSent = invitesSent; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    /** Whether the share link currently accepts responses. */
    public boolean isAcceptingResponses(LocalDateTime now) {
        if (!active) {
            return false;
        }
        if (startDate != null && now.isBefore(startDate)) {
            return false;
        }
        return endDate == null || !now.isAfter(endDate);
    }
}
