package com.example.questionnaire.model;

import jakarta.persistence.*;

@Entity
@Table(name = "answer_options")
public class AnswerOption {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String text;

    /** Stable code used in exports and show-if rules; kept when the wording changes. */
    @Column(name = "value_code", length = 64)
    private String valueCode;

    /** "Other (please specify)": picking this option asks for free text. */
    @Column(name = "allow_other")
    private Boolean allowOther;

    @Column(name = "order_index")
    private int orderIndex;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "question_id")
    private Question question;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getText() { return text; }
    public void setText(String text) { this.text = text; }
    public String getValueCode() { return valueCode; }
    public void setValueCode(String valueCode) { this.valueCode = valueCode; }
    public boolean isAllowOther() { return Boolean.TRUE.equals(allowOther); }
    public void setAllowOther(boolean allowOther) { this.allowOther = allowOther; }
    public int getOrderIndex() { return orderIndex; }
    public void setOrderIndex(int orderIndex) { this.orderIndex = orderIndex; }
    public Question getQuestion() { return question; }
    public void setQuestion(Question question) { this.question = question; }
}
