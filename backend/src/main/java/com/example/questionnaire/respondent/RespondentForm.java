package com.example.questionnaire.respondent;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.example.questionnaire.survey.ShowIf;

import java.util.List;
import java.util.Map;

/**
 * What a respondent sees: the pinned survey version's title, intro and pages. Nothing about the
 * owner, the campaign or other surveys. {@code id} is the database id the submission refers to;
 * {@code qid} is the stable id show-if rules use.
 */
public record RespondentForm(String title, String description, boolean requireLogin, List<Section> sections) {

    public record Section(String title, List<Question> questions) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Question(Long id, String qid, String text, String type, boolean required, ShowIf showIf,
                           Map<String, Object> config, List<Option> options) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Option(Long id, String value, String text, Boolean allowOther) {
    }
}
