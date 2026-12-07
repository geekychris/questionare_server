package com.example.questionnaire.warehouse;

import com.example.questionnaire.events.ResponseEventFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The published data contract: the single Java definition of the {@code data} member of a
 * {@code survey.response.submitted} event, with a PII class on every field. It generates
 * {@code docs/contract/survey-response.v1.schema.json} and {@code docs/contract/warehouse-tables.md};
 * ResponseContractTest fails when the committed files differ (regenerate with
 * {@code mvn -Dcontract.write=true test -Dtest=ResponseContractTest}).
 * PII classes: none | pseudonymous-identifier | quasi-identifier | may-contain-pii.
 */
public final class ResponseContract {

    private ResponseContract() {
    }

    public static final String SCHEMA_ID = ResponseEventFactory.DEFAULT_DATA_SCHEMA;

    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private static Map<String, Object> field(Object type, String pii, String description) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("description", description);
        m.put("x-pii", pii);
        return m;
    }

    private static Map<String, Object> with(Map<String, Object> m, String k, Object v) {
        m.put(k, v);
        return m;
    }

    /** Two entries in the given order ({@code Map.of} iterates in a different order on every JVM start). */
    private static Map<String, Object> ordered(String k1, Object v1, String k2, Object v2) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(k1, v1);
        m.put(k2, v2);
        return m;
    }

    private static List<String> nullable(String t) {
        return List.of(t, "null");
    }

    /** The JSON Schema (draft 2020-12) of an event's data. */
    public static Map<String, Object> schema() {
        return schema(SCHEMA_ID);
    }

    /** The schema with {@code $id} set to where this deployment publishes it ({@code app.events.dataschema}). */
    public static Map<String, Object> schema(String id) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("responseId", field("string", "none", "Id of the response (submission); stable across edits"));
        props.put("surveyId", field("integer", "none", "Survey id"));
        props.put("surveyKey", field("string", "none", "Stable key of the survey"));
        props.put("surveyVersion", field("integer", "none", "Version of the survey that was answered"));
        props.put("campaignId", field("integer", "none", "Campaign the response belongs to"));
        props.put("respondentId", field(nullable("string"), "pseudonymous-identifier",
                "Campaign-scoped pseudonym (p-<32 hex>); null for anonymous open-link responses. Never an email, name or sign-in subject"));
        props.put("submittedAt", with(field("string", "none", "When the response was first submitted (UTC)"), "format", "date-time"));
        props.put("revision", with(field("integer", "none", "1 = as first submitted; increases with each edit"), "minimum", 1));
        props.put("editedAt", with(field(nullable("string"), "none", "When the response was last edited (UTC), if ever"), "format", "date-time"));
        props.put("attributes", with(field("object", "quasi-identifier",
                "Recipient attributes (for example segment); present only when the campaign carries attributes"),
                "additionalProperties", Map.of("type", nullable("string"))));
        props.put("answers", with(field("object", "may-contain-pii",
                "Answers keyed by question machine name: choice value code, list of codes (multiple choice), number, or text; free text can contain personal data"),
                "additionalProperties", ordered("type", List.of("string", "number", "array"), "items", Map.of("type", "string"))));

        Map<String, Object> row = new LinkedHashMap<>();
        Map<String, Object> rowProps = new LinkedHashMap<>();
        rowProps.put("question", field("string", "none", "Question machine name"));
        rowProps.put("questionType", field("string", "none", "Question type"));
        rowProps.put("value", field(nullable("string"), "may-contain-pii", "The answer as text"));
        rowProps.put("valueNumber", field(nullable("number"), "none", "Numeric answer (rating, NPS)"));
        rowProps.put("valueChoice", field(nullable("string"), "none", "Picked option's value code"));
        row.put("type", "object");
        row.put("properties", rowProps);
        row.put("required", List.of("question", "questionType", "value", "valueNumber", "valueChoice"));
        props.put("answerRows", with(field("array", "may-contain-pii", "The answers in long format: one row per answer, one per picked option"), "items", row));

        Map<String, Object> s = new LinkedHashMap<>();
        s.put("$schema", "https://json-schema.org/draft/2020-12/schema");
        s.put("$id", id);
        s.put("title", "Survey response submitted (data of survey.response.submitted)");
        s.put("description", "Additive-only within major version 1. An email address, a name or a raw sign-in subject is never present.");
        s.put("type", "object");
        s.put("required", List.of("responseId", "surveyId", "surveyKey", "surveyVersion", "campaignId", "respondentId", "submittedAt", "revision", "answers", "answerRows"));
        s.put("properties", props);
        s.put("x-never-present", List.of("email", "name", "oidc-subject"));
        return s;
    }

    public static String schemaJson() {
        return schemaJson(SCHEMA_ID);
    }

    public static String schemaJson(String id) {
        try {
            return MAPPER.writeValueAsString(schema(id)) + "\n";
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The Trino/Iceberg table column list with the same PII classification, as markdown. */
    public static String tablesMarkdown() {
        StringBuilder b = new StringBuilder();
        b.append("# Warehouse tables\n\n");
        b.append("Generated from `ResponseContract` / `WarehouseTables` — do not edit by hand ")
                .append("(`mvn -Dcontract.write=true test -Dtest=ResponseContractTest`). Catalog `iceberg`, schema `surveys` by default.\n\n");
        b.append("PII classes: `none`, `pseudonymous-identifier`, `quasi-identifier`, `may-contain-pii`. ")
                .append("Email addresses and names are never in any table.\n");
        for (WarehouseTables.Table t : WarehouseTables.ALL) {
            b.append("\n## ").append(t.name()).append("\n\n").append(t.description()).append(" Key: `").append(String.join(", ", t.key())).append("`.\n\n");
            b.append("| column | type | pii | description |\n|---|---|---|---|\n");
            for (WarehouseTables.Column c : t.columns()) {
                b.append("| `").append(c.name()).append("` | `").append(c.type()).append("` | ").append(c.pii()).append(" | ")
                        .append(c.description()).append(" |\n");
            }
        }
        return b.toString();
    }

    /** Names of every property in the schema, nested included (for the "no email/name" check). */
    public static List<String> propertyNames() {
        List<String> out = new ArrayList<>();
        collect(schema(), out);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static void collect(Map<String, Object> node, List<String> out) {
        Object props = node.get("properties");
        if (props instanceof Map<?, ?> p) {
            ((Map<String, Object>) p).forEach((k, v) -> {
                out.add(k);
                if (v instanceof Map<?, ?> m) {
                    collect((Map<String, Object>) m, out);
                    Object items = m.get("items");
                    if (items instanceof Map<?, ?> im) {
                        collect((Map<String, Object>) im, out);
                    }
                }
            });
        }
    }
}
