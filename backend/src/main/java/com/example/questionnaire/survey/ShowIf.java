package com.example.questionnaire.survey;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * "Show this question only if another, earlier question has this answer."
 *
 * @param qid   the earlier question's qid
 * @param op    eq, neq, in or answered
 * @param value for eq/neq a string (yes/no, an option value, a rating); for in a list of those; none for answered
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ShowIf(String qid, String op, Object value) {
}
