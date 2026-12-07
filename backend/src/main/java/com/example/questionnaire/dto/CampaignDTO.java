package com.example.questionnaire.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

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
    // SURVEY-3 messages and link options. On input null leaves a value unchanged and "" resets a text to its default.
    private String inviteSubject;
    private String inviteBody;
    private String reminderSubject;
    private String reminderBody;
    private List<Integer> reminderDays;
    private String thankYouTitle;
    private String thankYouBody;
    private Boolean openLinkEnabled;
    private Boolean allowEdit;
    private Boolean carryAttributes;
    private long responseCount;
    /** On a campaign whose survey has a newer published version. */
    private Integer newerVersionAvailable;
    /** Legacy create only (no surveyId): the survey's intro text. Never written out. */
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String description;
    /** Legacy create only: the questions of the survey to create; echoed back in the compat response. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private List<LegacyQuestion> questions;

    /** A question as the pre-SURVEY-2 API took it (the FaaS survey-create function sends these). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class LegacyQuestion {
        private Long id;
        private String text;
        private String type;
        private Boolean required;
        private Integer orderIndex;
        private List<LegacyOption> options;
        private String machineName;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getText() { return text; }
        public void setText(String text) { this.text = text; }
        public String getType() { return type; }
        public void setType(String type) { this.type = type; }
        public Boolean getRequired() { return required; }
        public void setRequired(Boolean required) { this.required = required; }
        public Integer getOrderIndex() { return orderIndex; }
        public void setOrderIndex(Integer orderIndex) { this.orderIndex = orderIndex; }
        public List<LegacyOption> getOptions() { return options; }
        public void setOptions(List<LegacyOption> options) { this.options = options; }
        public String getMachineName() { return machineName; }
        public void setMachineName(String machineName) { this.machineName = machineName; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class LegacyOption {
        private Long id;
        private String text;
        private Integer orderIndex;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getText() { return text; }
        public void setText(String text) { this.text = text; }
        public Integer getOrderIndex() { return orderIndex; }
        public void setOrderIndex(Integer orderIndex) { this.orderIndex = orderIndex; }
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    /** Same as {@code name} (kept for mail and UI code). */
    public String getTitle() { return name; }
    /** Legacy create: the old API called the campaign's name {@code title}. */
    public void setTitle(String title) { if (name == null) { name = title; } }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public List<LegacyQuestion> getQuestions() { return questions; }
    public void setQuestions(List<LegacyQuestion> questions) { this.questions = questions; }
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
    public String getInviteSubject() { return inviteSubject; }
    public void setInviteSubject(String v) { this.inviteSubject = v; }
    public String getInviteBody() { return inviteBody; }
    public void setInviteBody(String v) { this.inviteBody = v; }
    public String getReminderSubject() { return reminderSubject; }
    public void setReminderSubject(String v) { this.reminderSubject = v; }
    public String getReminderBody() { return reminderBody; }
    public void setReminderBody(String v) { this.reminderBody = v; }
    public List<Integer> getReminderDays() { return reminderDays; }
    public void setReminderDays(List<Integer> v) { this.reminderDays = v; }
    public String getThankYouTitle() { return thankYouTitle; }
    public void setThankYouTitle(String v) { this.thankYouTitle = v; }
    public String getThankYouBody() { return thankYouBody; }
    public void setThankYouBody(String v) { this.thankYouBody = v; }
    public Boolean getOpenLinkEnabled() { return openLinkEnabled; }
    public void setOpenLinkEnabled(Boolean v) { this.openLinkEnabled = v; }
    public Boolean getAllowEdit() { return allowEdit; }
    public void setAllowEdit(Boolean v) { this.allowEdit = v; }
    public Boolean getCarryAttributes() { return carryAttributes; }
    public void setCarryAttributes(Boolean v) { this.carryAttributes = v; }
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
