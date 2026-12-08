package com.example.questionnaire.labelhive;

import jakarta.persistence.*;

import java.time.LocalDateTime;

/**
 * One question of one campaign sent to LabelHive as one job. A wizard run over several questions creates one
 * LabelingRun per question, tied together by {@code batchId}. The recorded opt-in fields say whether the owner allowed
 * recipient attributes to leave the system.
 */
@Entity
@Table(name = "labeling_runs", indexes = @Index(name = "ix_labeling_run_campaign", columnList = "campaign_id"))
public class LabelingRun {

    public enum State { DRAFT, PUSHING, RUNNING, COMPLETED, FAILED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "campaign_id", nullable = false)
    private Long campaignId;
    @Column(name = "batch_id", nullable = false, length = 36)
    private String batchId;
    /** Machine name of the labelled question. */
    @Column(nullable = false, length = 128)
    private String question;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private LabelPreset preset;
    @Column(name = "template_type", nullable = false, length = 32)
    private String templateType;
    /** The preset's labels (topics, span label) as comma-separated text. */
    @Column(length = 2000)
    private String labels;
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.LONG32VARCHAR)
    @Column(length = 4000)
    private String instructions;
    @Column(name = "judgments_per_item", nullable = false)
    private int judgmentsPerItem = 3;
    @Column(name = "gold_count", nullable = false)
    private int goldCount;
    @Column(nullable = false)
    private boolean redact = true;
    @Column(name = "attributes_allowed", nullable = false)
    private boolean attributesAllowed;
    @Column(name = "attribute_keys", length = 1000)
    private String attributeKeys;
    @Column(name = "allowed_by", length = 128)
    private String allowedBy;
    @Column(name = "allowed_at")
    private LocalDateTime allowedAt;
    @Column(name = "labelhive_job_id")
    private Long labelhiveJobId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private State state = State.DRAFT;
    @Column(name = "item_count", nullable = false)
    private int itemCount;
    @Column(name = "pushed_count", nullable = false)
    private int pushedCount;
    @Column(name = "completed_count", nullable = false)
    private int completedCount;
    @Column(name = "labeled_count", nullable = false)
    private int labeledCount;
    @Column(name = "mean_agreement")
    private Double meanAgreement;
    @Column(name = "gold_accuracy")
    private Double goldAccuracy;
    /** The last error, shortened; never contains a token. */
    @Column(name = "last_error", length = 500)
    private String lastError;
    @Column(name = "created_by", length = 128)
    private String createdBy;
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
    @Column(name = "last_pulled_at")
    private LocalDateTime lastPulledAt;

    public Long getId() { return id; }
    public void setId(Long v) { id = v; }
    public Long getCampaignId() { return campaignId; }
    public void setCampaignId(Long v) { campaignId = v; }
    public String getBatchId() { return batchId; }
    public void setBatchId(String v) { batchId = v; }
    public String getQuestion() { return question; }
    public void setQuestion(String v) { question = v; }
    public LabelPreset getPreset() { return preset; }
    public void setPreset(LabelPreset v) { preset = v; }
    public String getTemplateType() { return templateType; }
    public void setTemplateType(String v) { templateType = v; }
    public String getLabels() { return labels; }
    public void setLabels(String v) { labels = v; }
    public String getInstructions() { return instructions; }
    public void setInstructions(String v) { instructions = v; }
    public int getJudgmentsPerItem() { return judgmentsPerItem; }
    public void setJudgmentsPerItem(int v) { judgmentsPerItem = v; }
    public int getGoldCount() { return goldCount; }
    public void setGoldCount(int v) { goldCount = v; }
    public boolean isRedact() { return redact; }
    public void setRedact(boolean v) { redact = v; }
    public boolean isAttributesAllowed() { return attributesAllowed; }
    public void setAttributesAllowed(boolean v) { attributesAllowed = v; }
    public String getAttributeKeys() { return attributeKeys; }
    public void setAttributeKeys(String v) { attributeKeys = v; }
    public String getAllowedBy() { return allowedBy; }
    public void setAllowedBy(String v) { allowedBy = v; }
    public LocalDateTime getAllowedAt() { return allowedAt; }
    public void setAllowedAt(LocalDateTime v) { allowedAt = v; }
    public Long getLabelhiveJobId() { return labelhiveJobId; }
    public void setLabelhiveJobId(Long v) { labelhiveJobId = v; }
    public State getState() { return state; }
    public void setState(State v) { state = v; }
    public int getItemCount() { return itemCount; }
    public void setItemCount(int v) { itemCount = v; }
    public int getPushedCount() { return pushedCount; }
    public void setPushedCount(int v) { pushedCount = v; }
    public int getCompletedCount() { return completedCount; }
    public void setCompletedCount(int v) { completedCount = v; }
    public int getLabeledCount() { return labeledCount; }
    public void setLabeledCount(int v) { labeledCount = v; }
    public Double getMeanAgreement() { return meanAgreement; }
    public void setMeanAgreement(Double v) { meanAgreement = v; }
    public Double getGoldAccuracy() { return goldAccuracy; }
    public void setGoldAccuracy(Double v) { goldAccuracy = v; }
    public String getLastError() { return lastError; }
    public void setLastError(String v) { lastError = v == null ? null : (v.length() > 500 ? v.substring(0, 500) : v); }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String v) { createdBy = v; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime v) { createdAt = v; }
    public LocalDateTime getLastPulledAt() { return lastPulledAt; }
    public void setLastPulledAt(LocalDateTime v) { lastPulledAt = v; }

    public java.util.List<String> labelList() {
        return labels == null || labels.isBlank() ? java.util.List.of() : java.util.List.of(labels.split("\\u001f"));
    }

    public static String joinLabels(java.util.List<String> l) {
        return String.join("\u001f", l);
    }

    public java.util.List<String> attributeKeyList() {
        return attributeKeys == null || attributeKeys.isBlank() ? java.util.List.of() : java.util.List.of(attributeKeys.split(","));
    }
}
