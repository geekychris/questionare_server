package com.example.questionnaire.export;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns one free-text answer into a labeling task for the file export. The live integration (SURVEY-5, package
 * {@code labelhive}, docs/LABELING.md) does not use this: it speaks LabelHive's REST API. ASSUMPTION for this file format: nothing in this repository or its
 * tickets specifies LabelHive's import API, so this emits a generic task record (one JSON object per
 * line: {@code id}, {@code source}, {@code data}, {@code label_schema}, {@code metadata}). If LabelHive
 * expects another shape, change only this class (docs/EXPORT.md).
 */
public final class LabelHiveTaskFormatter {

    /** Suggested labels when the caller gives none. */
    public static final List<String> DEFAULT_SENTIMENT = List.of("positive", "neutral", "negative");
    public static final List<String> DEFAULT_TOPICS = List.of("usability", "performance", "pricing", "support", "features", "other");

    private LabelHiveTaskFormatter() {
    }

    public static Map<String, Object> task(long campaignId, String campaignName, long surveyId, String surveyKey,
                                           int surveyVersion, String submissionId, String field, String fieldText,
                                           String text, String submittedAt) {
        return task(campaignId, campaignName, surveyId, surveyKey, surveyVersion, submissionId, field, fieldText, text,
                submittedAt, null);
    }

    /** {@code attributes}: the respondent's list attributes when the campaign carries them (never email or name). */
    public static Map<String, Object> task(long campaignId, String campaignName, long surveyId, String surveyKey,
                                           int surveyVersion, String submissionId, String field, String fieldText,
                                           String text, String submittedAt, Map<String, String> attributes) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("id", "q-" + campaignId + "-" + submissionId + "-" + field);
        task.put("source", "questionnaire");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("text", text);
        data.put("field", field);
        data.put("survey", surveyKey);
        data.put("campaign", campaignId);
        data.put("survey_version", surveyVersion);
        data.put("submission_id", submissionId);
        if (attributes != null && !attributes.isEmpty()) {
            data.put("attributes", attributes);
        }
        task.put("data", data);
        task.put("label_schema", labelSchema());
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("question", fieldText);
        meta.put("survey_id", surveyId);
        meta.put("campaign_name", campaignName);
        meta.put("submitted_at", submittedAt);
        task.put("metadata", meta);
        return task;
    }

    public static Map<String, Object> labelSchema() {
        Map<String, Object> schema = new LinkedHashMap<>();
        List<Map<String, Object>> fields = new ArrayList<>();
        fields.add(field("sentiment", "single_choice", DEFAULT_SENTIMENT));
        fields.add(field("topic", "multi_choice", DEFAULT_TOPICS));
        schema.put("fields", fields);
        return schema;
    }

    /** A LinkedHashMap, not Map.of: the key order of a line must not change from one JVM run to the next. */
    private static Map<String, Object> field(String name, String type, List<String> classes) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("name", name);
        f.put("type", type);
        f.put("classes", classes);
        return f;
    }
}
