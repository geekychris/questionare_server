package com.example.questionnaire.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * A campaign (a published survey version sent to people) as the API shows and accepts it.
 * On create: surveyId (required), surveyVersion (default: latest published), name (default: the
 * survey's title), dates, requireLogin, webhookUrl/webhookEvents, recipientListId.
 */
public class CampaignDTO {
    private Long id;
    private String name;
    private Long surveyId;
    private String surveyKey;
    private Long surveyVersionId;
    private Integer surveyVersion;
    private LocalDateTime startDate;
    private LocalDateTime endDate;
    private Boolean active;
    private boolean requireLogin;
    private String shareToken;
    private String shareUrl;
    private boolean acceptingResponses;
    private String ownerName;
    private String webhookUrl;
    private List<String> webhookEvents;
    private Long recipientListId;
    private int invitesSent;
    private long responseCount;
    /** On a campaign whose survey has a newer published version. */
    private Integer newerVersionAvailable;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    /** Same as {@code name} (kept for mail and UI code). */
    public String getTitle() { return name; }
    public Long getSurveyId() { return surveyId; }
    public void setSurveyId(Long surveyId) { this.surveyId = surveyId; }
    public String getSurveyKey() { return surveyKey; }
    public void setSurveyKey(String surveyKey) { this.surveyKey = surveyKey; }
    public Long getSurveyVersionId() { return surveyVersionId; }
    public void setSurveyVersionId(Long surveyVersionId) { this.surveyVersionId = surveyVersionId; }
    public Integer getSurveyVersion() { return surveyVersion; }
    public void setSurveyVersion(Integer surveyVersion) { this.surveyVersion = surveyVersion; }
    public LocalDateTime getStartDate() { return startDate; }
    public void setStartDate(LocalDateTime startDate) { this.startDate = startDate; }
    public LocalDateTime getEndDate() { return endDate; }
    public void setEndDate(LocalDateTime endDate) { this.endDate = endDate; }
    public Boolean getActive() { return active; }
    public void setActive(Boolean active) { this.active = active; }
    public boolean isActive() { return Boolean.TRUE.equals(active); }
    public boolean isRequireLogin() { return requireLogin; }
    public void setRequireLogin(boolean requireLogin) { this.requireLogin = requireLogin; }
    public String getShareToken() { return shareToken; }
    public void setShareToken(String shareToken) { this.shareToken = shareToken; }
    public String getShareUrl() { return shareUrl; }
    public void setShareUrl(String shareUrl) { this.shareUrl = shareUrl; }
    public boolean isAcceptingResponses() { return acceptingResponses; }
    public void setAcceptingResponses(boolean acceptingResponses) { this.acceptingResponses = acceptingResponses; }
    public String getOwnerName() { return ownerName; }
    public void setOwnerName(String ownerName) { this.ownerName = ownerName; }
    public String getWebhookUrl() { return webhookUrl; }
    public void setWebhookUrl(String webhookUrl) { this.webhookUrl = webhookUrl; }
    public List<String> getWebhookEvents() { return webhookEvents; }
    public void setWebhookEvents(List<String> webhookEvents) { this.webhookEvents = webhookEvents; }
    public Long getRecipientListId() { return recipientListId; }
    public void setRecipientListId(Long recipientListId) { this.recipientListId = recipientListId; }
    public int getInvitesSent() { return invitesSent; }
    public void setInvitesSent(int invitesSent) { this.invitesSent = invitesSent; }
    public long getResponseCount() { return responseCount; }
    public void setResponseCount(long responseCount) { this.responseCount = responseCount; }
    public Integer getNewerVersionAvailable() { return newerVersionAvailable; }
    public void setNewerVersionAvailable(Integer newerVersionAvailable) { this.newerVersionAvailable = newerVersionAvailable; }
}
