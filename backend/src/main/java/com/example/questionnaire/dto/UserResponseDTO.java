package com.example.questionnaire.dto;

import java.time.LocalDateTime;

public class UserResponseDTO {
    private Long id;
    private Long questionId;
    private String userId;
    private String textResponse;
    private Long selectedOptionId;
    private LocalDateTime submissionDate;

    private String submissionId;
    private String question;
    private java.util.List<Label> labels = new java.util.ArrayList<>();

    /** A label LabelHive's workers agreed on for this answer (SURVEY-5). Empty when the answer was never labelled. */
    public record Label(Long runId, String question, String template, String label, Double agreement, int judgments,
                        String status, boolean gold, Boolean goldCorrect) {
    }

    public String getSubmissionId() { return submissionId; }
    public void setSubmissionId(String submissionId) { this.submissionId = submissionId; }
    public String getQuestion() { return question; }
    public void setQuestion(String question) { this.question = question; }
    public java.util.List<Label> getLabels() { return labels; }
    public void setLabels(java.util.List<Label> labels) { this.labels = labels == null ? new java.util.ArrayList<>() : labels; }

    // Getters and Setters
    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getQuestionId() {
        return questionId;
    }

    public void setQuestionId(Long questionId) {
        this.questionId = questionId;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getTextResponse() {
        return textResponse;
    }

    public void setTextResponse(String textResponse) {
        this.textResponse = textResponse;
    }

    public Long getSelectedOptionId() {
        return selectedOptionId;
    }

    public void setSelectedOptionId(Long selectedOptionId) {
        this.selectedOptionId = selectedOptionId;
    }

    public LocalDateTime getSubmissionDate() {
        return submissionDate;
    }

    public void setSubmissionDate(LocalDateTime submissionDate) {
        this.submissionDate = submissionDate;
    }
}

