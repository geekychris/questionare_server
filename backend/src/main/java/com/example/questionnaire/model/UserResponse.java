package com.example.questionnaire.model;

import jakarta.persistence.*;

import java.time.LocalDateTime;

/**
 * One stored answer value. A submission is all rows with the same {@code submissionId}; a
 * multiple-choice answer is one row per picked option.
 */
@Entity
@Table(name = "user_responses")
public class UserResponse {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "question_id", nullable = false)
    private Question question;

    @Column(name = "user_id", nullable = false)
    private String userId;

    /** Text answers, yes/no ("yes"/"no"), dates (ISO), and the "other" text of a choice. */
    @Column(name = "text_response", length = 2000)
    private String textResponse;

    /** Rating and NPS answers. */
    @Column(name = "numeric_response")
    private Double numericResponse;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "selected_option_id")
    private AnswerOption selectedOption;

    @Column(name = "submission_date", nullable = false)
    private LocalDateTime submissionDate = LocalDateTime.now();

    @Column(name = "submission_id", length = 128)
    private String submissionId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "campaign_id")
    private Campaign campaign;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "survey_version_id")
    private SurveyVersion surveyVersion;

    /** Set for answers given through a personal link ({@code campaign_recipients.id}); null otherwise. */
    @Column(name = "recipient_id")
    private Long recipientId;

    /** When the submission was last edited (allow-edit campaigns); null if never. */
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    public Long getRecipientId() { return recipientId; }
    public void setRecipientId(Long recipientId) { this.recipientId = recipientId; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Question getQuestion() { return question; }
    public void setQuestion(Question question) { this.question = question; }
    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
    public String getTextResponse() { return textResponse; }
    public void setTextResponse(String textResponse) { this.textResponse = textResponse; }
    public Double getNumericResponse() { return numericResponse; }
    public void setNumericResponse(Double numericResponse) { this.numericResponse = numericResponse; }
    public AnswerOption getSelectedOption() { return selectedOption; }
    public void setSelectedOption(AnswerOption selectedOption) { this.selectedOption = selectedOption; }
    public LocalDateTime getSubmissionDate() { return submissionDate; }
    public void setSubmissionDate(LocalDateTime submissionDate) { this.submissionDate = submissionDate; }
    public String getSubmissionId() { return submissionId; }
    public void setSubmissionId(String submissionId) { this.submissionId = submissionId; }
    public Campaign getCampaign() { return campaign; }
    public void setCampaign(Campaign campaign) { this.campaign = campaign; }
    public SurveyVersion getSurveyVersion() { return surveyVersion; }
    public void setSurveyVersion(SurveyVersion surveyVersion) { this.surveyVersion = surveyVersion; }
}
