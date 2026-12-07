package com.example.questionnaire.events;

import com.example.questionnaire.export.SubmissionAnswers;
import com.example.questionnaire.model.Campaign;
import com.example.questionnaire.model.Question;
import com.example.questionnaire.model.QuestionType;
import com.example.questionnaire.model.UserResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Builds the {@code survey.response.submitted} CloudEvent (docs/WAREHOUSE.md, docs/contract). Never an
 * email, a name or a raw sign-in subject: the respondent is a campaign-scoped pseudonym.
 */
@Component
public class ResponseEventFactory {

    public static final String TYPE = "survey.response.submitted";
    /** The default {@code dataschema}; deployments set {@code app.events.dataschema} (EVENTS_DATASCHEMA) to where the contract is published. */
    public static final String DEFAULT_DATA_SCHEMA = "urn:questionnaire:schema:survey-response:1";

    private static final UUID NAMESPACE = UUID.fromString("5b0c6a52-7d1e-4f55-9a1c-0d2a1f7b9e41");

    private final ObjectMapper json;
    private final String dataSchema;

    public ResponseEventFactory(ObjectMapper json, EventProperties props) {
        this.json = json;
        this.dataSchema = props.getDataschema();
    }

    /** What the factory needs to know about one stored submission. */
    public record Input(Campaign campaign, String submissionId, List<UserResponse> rows, int revision,
                        String respondentPseudonym, LocalDateTime submittedAt, LocalDateTime editedAt,
                        Map<String, String> attributes) {
    }

    /** The finished event: its id, the envelope JSON and the identifiers the outbox indexes. */
    public record Built(String eventId, String type, String subject, Long campaignId, String submissionId,
                        int revision, String envelopeJson) {
    }

    /** Version 5 (name-based, SHA-1) UUID: the same submission and revision always get the same id. */
    public static String eventId(String submissionId, int revision) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            sha1.update(ByteBuffer.allocate(16).putLong(NAMESPACE.getMostSignificantBits()).putLong(NAMESPACE.getLeastSignificantBits()).array());
            sha1.update((submissionId + "/" + revision).getBytes(StandardCharsets.UTF_8));
            byte[] h = sha1.digest();
            h[6] = (byte) ((h[6] & 0x0f) | 0x50);
            h[8] = (byte) ((h[8] & 0x3f) | 0x80);
            ByteBuffer b = ByteBuffer.wrap(h);
            return new UUID(b.getLong(), b.getLong()).toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String utc(LocalDateTime t) {
        return t == null ? null : t.atZone(ZoneId.systemDefault()).withZoneSameInstant(ZoneOffset.UTC).toOffsetDateTime().toString();
    }

    public Built build(Input in) {
        Campaign c = in.campaign();
        long surveyId = c.getSurveyVersion().getSurvey().getId();
        String eventId = eventId(in.submissionId(), in.revision());

        List<UserResponse> rows = new ArrayList<>(in.rows());
        rows.sort(Comparator.comparingInt((UserResponse r) -> r.getQuestion().getOrderIndex()).thenComparing(UserResponse::getId));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("responseId", in.submissionId());
        data.put("surveyId", surveyId);
        data.put("surveyKey", c.getSurveyVersion().getSurvey().getKey());
        data.put("surveyVersion", c.getSurveyVersion().getVersionNo());
        data.put("campaignId", c.getId());
        data.put("respondentId", in.respondentPseudonym());
        data.put("submittedAt", utc(in.submittedAt()));
        data.put("revision", in.revision());
        data.put("editedAt", utc(in.editedAt()));
        if (c.isCarryAttributes() && in.attributes() != null && !in.attributes().isEmpty()) {
            data.put("attributes", new LinkedHashMap<>(in.attributes()));
        }
        data.put("answers", SubmissionAnswers.byName(rows));
        data.put("answerRows", answerRows(rows));

        Map<String, Object> env = new LinkedHashMap<>();
        env.put("specversion", "1.0");
        env.put("id", eventId);
        env.put("type", TYPE);
        env.put("source", "/surveys/" + surveyId);
        env.put("subject", in.submissionId());
        env.put("time", utc(in.editedAt() != null ? in.editedAt() : in.submittedAt()));
        env.put("datacontenttype", "application/json");
        env.put("dataschema", dataSchema);
        env.put("data", data);
        try {
            return new Built(eventId, TYPE, in.submissionId(), c.getId(), in.submissionId(), in.revision(), json.writeValueAsString(env));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The long format: one row per stored answer row (so a multiple-choice answer is one row per picked option). */
    public static List<Map<String, Object>> answerRows(List<UserResponse> rows) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (UserResponse r : rows) {
            Question q = r.getQuestion();
            String name = q.getMachineName() != null ? q.getMachineName() : "q" + q.getId();
            QuestionType t = q.questionType();
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("question", name);
            a.put("questionType", t == null ? q.getType() : t.name());
            if (r.getSelectedOption() != null) {
                String code = r.getSelectedOption().getValueCode() != null ? r.getSelectedOption().getValueCode()
                        : String.valueOf(r.getSelectedOption().getId());
                a.put("value", code);
                a.put("valueNumber", null);
                a.put("valueChoice", code);
                out.add(a);
                if (r.getTextResponse() != null) { // the free text of an "other" option
                    Map<String, Object> o = new LinkedHashMap<>();
                    o.put("question", name + "_other");
                    o.put("questionType", "OTHER_TEXT");
                    o.put("value", r.getTextResponse());
                    o.put("valueNumber", null);
                    o.put("valueChoice", null);
                    out.add(o);
                }
            } else if (r.getNumericResponse() != null) {
                double d = r.getNumericResponse();
                a.put("value", d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d));
                a.put("valueNumber", d);
                a.put("valueChoice", null);
                out.add(a);
            } else if (r.getTextResponse() != null) {
                a.put("value", r.getTextResponse());
                a.put("valueNumber", null);
                a.put("valueChoice", null);
                out.add(a);
            }
        }
        return out;
    }

    /** Parses back the {@code data} member of a stored envelope. */
    public com.fasterxml.jackson.databind.JsonNode data(String envelopeJson) {
        try {
            return json.readTree(envelopeJson).get("data");
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

}
