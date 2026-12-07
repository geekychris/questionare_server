package com.example.questionnaire.respondent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * {@code POST /r/{token}/responses} body: one answer per question the respondent saw.
 * Single choice and other: {@code optionId} (+ {@code otherText}); multiple choice: {@code optionIds};
 * rating, NPS, yes/no and date: {@code value} ("4", "yes", "2026-12-31"); text: {@code text}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Submission(List<Answer> answers, String stamp, String website) {

    /** Answers only (no bot-check fields), for callers and tests that build a submission directly. */
    public Submission(List<Answer> answers) {
        this(answers, null, null);
    }


    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Answer(Long questionId, Long optionId, String text, List<Long> optionIds, String value, String otherText) {
    }
}
