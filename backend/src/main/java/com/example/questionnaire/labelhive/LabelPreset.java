package com.example.questionnaire.labelhive;

import java.util.List;
import java.util.Map;

/**
 * The four ways to label a text answer, as LabelHive jobs. No new LabelHive template: sentiment and topic are
 * MULTIPLE_CHOICE (single and multi select), span is SPAN_ANNOTATION, summary is FREE_TEXT.
 */
public enum LabelPreset {
    SENTIMENT("MULTIPLE_CHOICE"), TOPIC("MULTIPLE_CHOICE"), SPAN("SPAN_ANNOTATION"), SUMMARY("FREE_TEXT");

    public static final List<String> SENTIMENT_CHOICES = List.of("positive", "neutral", "negative", "mixed");

    private final String templateType;

    LabelPreset(String templateType) {
        this.templateType = templateType;
    }

    public String templateType() {
        return templateType;
    }

    /** The LabelHive templateConfig. {@code labels}: topics for TOPIC, the thing to highlight for SPAN (default "mention"). */
    public Map<String, Object> config(List<String> labels) {
        List<String> l = labels == null ? List.of() : labels.stream().map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
        return switch (this) {
            case SENTIMENT -> Map.of("choices", SENTIMENT_CHOICES);
            case TOPIC -> {
                if (l.size() < 2) {
                    throw new IllegalArgumentException("topic labelling needs at least two topics");
                }
                yield Map.of("choices", l, "allowMultiple", true);
            }
            case SPAN -> Map.of("labels", l.isEmpty() ? List.of("mention") : l);
            case SUMMARY -> Map.of();
        };
    }

    /** The labels kept on the run (what the UI shows). */
    public List<String> effectiveLabels(List<String> labels) {
        return switch (this) {
            case SENTIMENT -> SENTIMENT_CHOICES;
            case SUMMARY -> List.of();
            default -> {
                @SuppressWarnings("unchecked")
                List<String> out = (List<String>) config(labels).getOrDefault(this == TOPIC ? "choices" : "labels", List.of());
                yield out;
            }
        };
    }

    /** Rejects a gold answer LabelHive's template would reject, so the owner hears about it before anything is sent. */
    public void validateAnswer(List<String> labels, com.fasterxml.jackson.databind.JsonNode a) {
        switch (this) {
            case SENTIMENT -> {
                if (!a.hasNonNull("choice") || !SENTIMENT_CHOICES.contains(a.get("choice").asText())) {
                    throw new IllegalArgumentException("choose one of " + String.join(", ", SENTIMENT_CHOICES));
                }
            }
            case TOPIC -> {
                if (!a.has("choices") || !a.get("choices").isArray() || a.get("choices").isEmpty()) {
                    throw new IllegalArgumentException("give at least one topic");
                }
                for (com.fasterxml.jackson.databind.JsonNode c : a.get("choices")) {
                    if (!labels.contains(c.asText())) {
                        throw new IllegalArgumentException("'" + c.asText() + "' is not one of the topics: " + String.join(", ", labels));
                    }
                }
            }
            case SPAN -> {
                if (!a.has("spans") || !a.get("spans").isArray()) {
                    throw new IllegalArgumentException("spans are needed");
                }
                for (com.fasterxml.jackson.databind.JsonNode sp : a.get("spans")) {
                    int st = sp.path("start").asInt(-1), en = sp.path("end").asInt(-1);
                    if (st < 0 || en <= st) {
                        throw new IllegalArgumentException("a span needs 0 <= start < end");
                    }
                    if (!labels.contains(sp.path("label").asText())) {
                        throw new IllegalArgumentException("span label '" + sp.path("label").asText() + "' is not one of: " + String.join(", ", labels));
                    }
                }
            }
            case SUMMARY -> {
                if (a.path("text").asText("").isBlank()) {
                    throw new IllegalArgumentException("the expected summary text is empty");
                }
            }
        }
    }

    /** Short display of a consensus answer, and the canonical string stored in the warehouse. */
    public static String display(com.fasterxml.jackson.databind.JsonNode answer) {
        if (answer == null || answer.isNull()) {
            return null;
        }
        if (answer.hasNonNull("choice")) {
            return answer.get("choice").asText();
        }
        if (answer.has("choices")) {
            List<String> l = new java.util.ArrayList<>();
            answer.get("choices").forEach(n -> l.add(n.asText()));
            java.util.Collections.sort(l);
            return String.join(",", l);
        }
        if (answer.hasNonNull("text")) {
            return answer.get("text").asText();
        }
        return answer.toString();
    }
}
