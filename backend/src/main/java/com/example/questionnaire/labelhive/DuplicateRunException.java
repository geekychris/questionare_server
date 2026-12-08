package com.example.questionnaire.labelhive;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

/** A labelling run already exists for the question: 409 with the existing run's id (use "push new answers"). */
public class DuplicateRunException extends ResponseStatusException {
    private final Map<String, Long> existingRuns;

    public DuplicateRunException(Map<String, Long> existingRuns) {
        super(HttpStatus.CONFLICT, message(existingRuns));
        this.existingRuns = new LinkedHashMap<>(existingRuns);
    }

    private static String message(Map<String, Long> m) {
        Map.Entry<String, Long> e = m.entrySet().iterator().next();
        return "A labelling run already exists for '" + e.getKey() + "' (run " + e.getValue() + "); use push new answers";
    }

    public Long getExistingRunId() {
        return existingRuns.values().iterator().next();
    }

    public Map<String, Long> getExistingRuns() {
        return existingRuns;
    }
}
