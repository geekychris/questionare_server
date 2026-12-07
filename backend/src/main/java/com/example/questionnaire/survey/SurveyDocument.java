package com.example.questionnaire.survey;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/**
 * The builder API's whole-survey document: what {@code GET /api/surveys/{id}} returns and
 * {@code PUT /api/surveys/{id}/draft} accepts. Read-only fields (status, versionNo, ...) are
 * ignored on input.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SurveyDocument(Long id, String key, Long versionId, Integer versionNo, String status,
                             Boolean editable, Boolean everPublished, Integer latestPublishedVersion,
                             String title, String intro, List<SectionDoc> sections) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SectionDoc(Long id, String title, List<QuestionDoc> questions) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record QuestionDoc(String qid, String machineName, String type, String text, boolean required,
                              ShowIf showIf, Map<String, Object> config, List<OptionDoc> options) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OptionDoc(String value, String text, Boolean allowOther) {
    }

    /** All questions of all sections, in order. */
    public List<QuestionDoc> allQuestions() {
        return sections == null ? List.of() : sections.stream()
                .filter(s -> s != null && s.questions() != null)
                .flatMap(s -> s.questions().stream()).toList();
    }
}
