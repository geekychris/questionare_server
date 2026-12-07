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

    // ---- SURVEY-3: messages and link options (all nullable or defaulted, so existing rows keep working)

    @Column(name = "invite_subject", length = 200)
    private String inviteSubject;
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.LONG32VARCHAR)
    @Column(name = "invite_body", length = 4000)
    private String inviteBody;
    @Column(name = "reminder_subject", length = 200)
    private String reminderSubject;
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.LONG32VARCHAR)
    @Column(name = "reminder_body", length = 4000)
    private String reminderBody;
    /** Comma-separated days after the invite at which non-responders get a reminder, e.g. "3,7". */
    @Column(name = "reminder_days", length = 64)
    private String reminderDays;
    @Column(name = "thank_you_title", length = 200)
    private String thankYouTitle;
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.LONG32VARCHAR)
    @Column(name = "thank_you_body", length = 2000)
    private String thankYouBody;

    /**
     * The anonymous {@code /r/<shareToken>} link. Off for new campaigns (one submission per personal link);
     * on for campaigns that existed before SURVEY-3, which relied on it: the column default backfills
     * existing rows when the column is added, and the legacy migration sets it explicitly.
     */
    @Column(name = "open_link_enabled", nullable = false)
    @ColumnDefault("true")
    private boolean openLinkEnabled = false;

    /** A personal link may be used again to change the answers until the campaign closes. */
    @Column(name = "allow_edit", nullable = false)
    @ColumnDefault("false")
    private boolean allowEdit;

    /** Copy the recipient's list attributes into the response export. */
    @Column(name = "carry_attributes", nullable = false)
    @ColumnDefault("false")
    private boolean carryAttributes;

    public String getInviteSubject() { return inviteSubject; }
    public void setInviteSubject(String v) { this.inviteSubject = v; }
    public String getInviteBody() { return inviteBody; }
    public void setInviteBody(String v) { this.inviteBody = v; }
    public String getReminderSubject() { return reminderSubject; }
    public void setReminderSubject(String v) { this.reminderSubject = v; }
    public String getReminderBody() { return reminderBody; }
    public void setReminderBody(String v) { this.reminderBody = v; }
    public String getReminderDays() { return reminderDays; }
    public void setReminderDays(String v) { this.reminderDays = v; }
    public String getThankYouTitle() { return thankYouTitle; }
    public void setThankYouTitle(String v) { this.thankYouTitle = v; }
    public String getThankYouBody() { return thankYouBody; }
    public void setThankYouBody(String v) { this.thankYouBody = v; }
    public boolean isOpenLinkEnabled() { return openLinkEnabled; }
    public void setOpenLinkEnabled(boolean v) { this.openLinkEnabled = v; }
    public boolean isAllowEdit() { return allowEdit; }
    public void setAllowEdit(boolean v) { this.allowEdit = v; }
    public boolean isCarryAttributes() { return carryAttributes; }
    public void setCarryAttributes(boolean v) { this.carryAttributes = v; }

    /** The reminder offsets in days, ascending as stored; empty when none. */
    public java.util.List<Integer> reminderDayList() {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        if (reminderDays != null) {
            for (String p : reminderDays.split(",")) {
                if (!p.isBlank()) out.add(Integer.parseInt(p.trim()));
            }
        }
        return out;
    }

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
