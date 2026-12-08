package com.example.questionnaire.labelhive;

import jakarta.persistence.*;

/** One response answer sent (or to be sent) to LabelHive. The pseudonymous {@code externalId} is the only link back. */
@Entity
@Table(name = "labeling_items",
        uniqueConstraints = @UniqueConstraint(name = "uk_labeling_item_ext", columnNames = {"run_id", "external_id"}),
        indexes = @Index(name = "ix_labeling_item_run", columnList = "run_id"))
public class LabelingItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "run_id", nullable = false)
    private Long runId;
    @Column(name = "external_id", nullable = false, length = 64)
    private String externalId;
    /** Null for a typed gold example that is not a response. */
    @Column(name = "submission_id", length = 128)
    private String submissionId;
    @Column(nullable = false)
    private boolean gold;
    @Column(nullable = false)
    private boolean pushed;
    /** For a gold item: the expected answer (JSON, LabelHive's answer shape). */
    @Column(name = "gold_answer", length = 2000)
    private String goldAnswer;
    /** For a typed gold example only: the text the author wrote. Respondent text is never stored here. */
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.LONG32VARCHAR)
    @Column(name = "gold_text", length = 4000)
    private String goldText;

    public Long getId() { return id; }
    public Long getRunId() { return runId; }
    public void setRunId(Long v) { runId = v; }
    public String getExternalId() { return externalId; }
    public void setExternalId(String v) { externalId = v; }
    public String getSubmissionId() { return submissionId; }
    public void setSubmissionId(String v) { submissionId = v; }
    public boolean isGold() { return gold; }
    public void setGold(boolean v) { gold = v; }
    public String getGoldAnswer() { return goldAnswer; }
    public void setGoldAnswer(String v) { goldAnswer = v; }
    public String getGoldText() { return goldText; }
    public void setGoldText(String v) { goldText = v; }
    public boolean isPushed() { return pushed; }
    public void setPushed(boolean v) { pushed = v; }
}
