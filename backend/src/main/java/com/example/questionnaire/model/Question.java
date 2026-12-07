package com.example.questionnaire.model;

import jakarta.persistence.*;

import java.util.ArrayList;
import java.util.List;

/**
 * A question in one survey version. {@code qid} (stable across versions) and {@code machineName}
 * (snake_case, the column name in exports) never change once the question has been published.
 */
@Entity
@Table(name = "questions")
public class Question {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String text;

    /** A {@link QuestionType} name (legacy rows are migrated to these). */
    private String type;

    private boolean required;

    @Column(name = "order_index")
    private int orderIndex;

    @Column(length = 36)
    private String qid;

    @Column(name = "machine_name", length = 64)
    private String machineName;

    /** JSON, e.g. {"max":5} for RATING. */
    @Column(name = "config", length = 1000)
    private String config;

    /** JSON {"qid":..,"op":..,"value":..} or null. */
    @Column(name = "show_if", length = 2000)
    private String showIf;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "survey_version_id")
    private SurveyVersion surveyVersion;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "section_id")
    private Section section;

    @OneToMany(mappedBy = "question", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("orderIndex ASC")
    private List<AnswerOption> options = new ArrayList<>();

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getText() { return text; }
    public void setText(String text) { this.text = text; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public boolean isRequired() { return required; }
    public void setRequired(boolean required) { this.required = required; }
    public int getOrderIndex() { return orderIndex; }
    public void setOrderIndex(int orderIndex) { this.orderIndex = orderIndex; }
    public String getQid() { return qid; }
    public void setQid(String qid) { this.qid = qid; }
    public String getMachineName() { return machineName; }
    public void setMachineName(String machineName) { this.machineName = machineName; }
    public String getConfig() { return config; }
    public void setConfig(String config) { this.config = config; }
    public String getShowIf() { return showIf; }
    public void setShowIf(String showIf) { this.showIf = showIf; }
    public SurveyVersion getSurveyVersion() { return surveyVersion; }
    public void setSurveyVersion(SurveyVersion surveyVersion) { this.surveyVersion = surveyVersion; }
    public Section getSection() { return section; }
    public void setSection(Section section) { this.section = section; }
    public List<AnswerOption> getOptions() { return options; }
    public void setOptions(List<AnswerOption> options) { this.options = options; }

    public QuestionType questionType() {
        return QuestionType.parse(type);
    }

    public void addOption(AnswerOption option) {
        options.add(option);
        option.setQuestion(this);
    }
}
