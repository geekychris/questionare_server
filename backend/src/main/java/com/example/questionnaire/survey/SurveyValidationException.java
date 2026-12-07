package com.example.questionnaire.survey;

import java.util.List;

/** A survey document that cannot be saved or published; becomes a 400 with {@code errors: [{path, message}]}. */
public class SurveyValidationException extends RuntimeException {

    public record Problem(String path, String message) {
    }

    private final List<Problem> problems;

    public SurveyValidationException(List<Problem> problems) {
        super("invalid survey: " + problems.size() + " problem(s)");
        this.problems = problems;
    }

    public List<Problem> problems() {
        return problems;
    }
}
