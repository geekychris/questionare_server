package com.example.questionnaire.labelhive;

import jakarta.persistence.*;

import java.time.LocalDateTime;

/** The label LabelHive's workers agreed on for one response's answer to one question. */
@Entity
@Table(name = "response_labels",
        uniqueConstraints = @UniqueConstraint(name = "uk_response_label", columnNames = {"run_id", "submission_id"}),
        indexes = {@Index(name = "ix_response_label_campaign", columnList = "campaign_id"),
                @Index(name = "ix_response_label_sync", columnList = "warehouse_synced_at")})
public class ResponseLabel {

    public enum Status { PARTIAL, FINAL }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "run_id", nullable = false)
    private Long runId;
    @Column(name = "campaign_id", nullable = false)
    private Long campaignId;
    @Column(name = "submission_id", nullable = false, length = 128)
    private String submissionId;
    @Column(nullable = false, length = 128)
    private String question;
    @Column(name = "template_type", nullable = false, length = 32)
    private String templateType;
    /** The consensus answer as LabelHive returned it (JSON). */
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.LONG32VARCHAR)
    @Column(name = "label_json", length = 8000)
    private String labelJson;
    /** The label as one string: the choice, the comma-joined choices, the summary, or the spans as JSON. */
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.LONG32VARCHAR)
    @Column(name = "label_text", length = 4000)
    private String labelText;
    private Double agreement;
    @Column(nullable = false)
    private int judgments;
    @Column(nullable = false)
    private boolean gold;
    @Column(name = "gold_correct")
    private Boolean goldCorrect;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private Status status = Status.PARTIAL;
    @Column(name = "labeled_at", nullable = false)
    private LocalDateTime labeledAt = LocalDateTime.now();
    /** Null until the row has reached the warehouse (or when the warehouse is off). */
    @Column(name = "warehouse_synced_at")
    private LocalDateTime warehouseSyncedAt;

    public Long getId() { return id; }
    public Long getRunId() { return runId; }
    public void setRunId(Long v) { runId = v; }
    public Long getCampaignId() { return campaignId; }
    public void setCampaignId(Long v) { campaignId = v; }
    public String getSubmissionId() { return submissionId; }
    public void setSubmissionId(String v) { submissionId = v; }
    public String getQuestion() { return question; }
    public void setQuestion(String v) { question = v; }
    public String getTemplateType() { return templateType; }
    public void setTemplateType(String v) { templateType = v; }
    public String getLabelJson() { return labelJson; }
    public void setLabelJson(String v) { labelJson = v; }
    public String getLabelText() { return labelText; }
    public void setLabelText(String v) { labelText = v; }
    public Double getAgreement() { return agreement; }
    public void setAgreement(Double v) { agreement = v; }
    public int getJudgments() { return judgments; }
    public void setJudgments(int v) { judgments = v; }
    public boolean isGold() { return gold; }
    public void setGold(boolean v) { gold = v; }
    public Boolean getGoldCorrect() { return goldCorrect; }
    public void setGoldCorrect(Boolean v) { goldCorrect = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { status = v; }
    public LocalDateTime getLabeledAt() { return labeledAt; }
    public void setLabeledAt(LocalDateTime v) { labeledAt = v; }
    public LocalDateTime getWarehouseSyncedAt() { return warehouseSyncedAt; }
    public void setWarehouseSyncedAt(LocalDateTime v) { warehouseSyncedAt = v; }
}
