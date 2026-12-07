package com.example.questionnaire.export;

import com.example.questionnaire.model.QuestionType;
import com.example.questionnaire.model.UserResponse;
import com.example.questionnaire.model.Question;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One submission's answers as a flat map keyed by question machine name, the shape exports and the
 * webhook share. Choices are the option's stable value code (a list for multiple choice); the free
 * text of an "other" answer is under {@code <name>_other}; rating and NPS are numbers; yes/no is
 * "yes"/"no"; dates are ISO; text is text. Unanswered questions are absent.
 */
public final class SubmissionAnswers {

    private SubmissionAnswers() {
    }

    public static Map<String, Object> byName(List<UserResponse> rows) {
        List<UserResponse> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparingInt((UserResponse r) -> r.getQuestion().getOrderIndex()).thenComparing(UserResponse::getId));
        Map<String, Object> out = new LinkedHashMap<>();
        for (UserResponse r : sorted) {
            Question q = r.getQuestion();
            String name = q.getMachineName() != null ? q.getMachineName() : "q" + q.getId();
            QuestionType t = q.questionType();
            if (r.getSelectedOption() != null) {
                String code = r.getSelectedOption().getValueCode() != null ? r.getSelectedOption().getValueCode()
                        : String.valueOf(r.getSelectedOption().getId());
                if (t == QuestionType.MULTIPLE_CHOICE) {
                    @SuppressWarnings("unchecked")
                    List<Object> list = (List<Object>) out.computeIfAbsent(name, k -> new ArrayList<>());
                    list.add(code);
                } else {
                    out.put(name, code);
                }
                if (r.getTextResponse() != null) {
                    out.put(name + "_other", r.getTextResponse());
                }
            } else if (r.getNumericResponse() != null) {
                double d = r.getNumericResponse();
                out.put(name, d == Math.rint(d) ? (Object) (long) d : (Object) d);
            } else if (r.getTextResponse() != null) {
                out.put(name, r.getTextResponse());
            }
        }
        return out;
    }
}
