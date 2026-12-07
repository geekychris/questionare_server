package com.example.questionnaire.events;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The envelope as stored in the outbox after real submissions (the factory needs persisted entities). */
class ResponseEventFactoryTest extends EventsFlowBase {

    @Test
    void envelopeIsACloudEvent10WithUtcTimesAndMachineNamedAnswers() throws Exception {
        String token = campaign(CREATOR, null).get("shareToken").asText();
        submitOpen(token, "because");
        Map<String, Object> row = jdbc.queryForMap("select * from event_outbox");
        JsonNode e = json.readTree((String) row.get("payload"));
        assertThat(e.get("specversion").asText()).isEqualTo("1.0");
        assertThat(e.get("type").asText()).isEqualTo(ResponseEventFactory.TYPE);
        assertThat(e.get("source").asText()).startsWith("/surveys/");
        assertThat(e.get("subject").asText()).isEqualTo(e.get("data").get("responseId").asText());
        assertThat(e.get("id").asText()).isEqualTo(ResponseEventFactory.eventId(e.get("subject").asText(), 1));
        JsonNode d = e.get("data");
        assertThat(d.get("submittedAt").asText()).endsWith("Z");
        assertThat(d.get("surveyVersion").asInt()).isEqualTo(1);
        assertThat(d.get("campaignId").asLong()).isPositive();
        assertThat(d.get("answers").get("why").asText()).isEqualTo("because");
        assertThat(d.has("attributes")).isFalse(); // anonymous open link
        assertThat(d.get("answerRows").size()).isGreaterThanOrEqualTo(d.get("answers").size());
    }

    @Test
    void theIdIsDeterministicPerSubmissionAndRevision() {
        assertThat(ResponseEventFactory.eventId("s-1", 1)).isEqualTo(ResponseEventFactory.eventId("s-1", 1))
                .isNotEqualTo(ResponseEventFactory.eventId("s-1", 2)).isNotEqualTo(ResponseEventFactory.eventId("s-2", 1))
                .matches("[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    }

    @Test
    void personalEventNeverContainsTheSeededEmailNameOrAttributesWithoutCarry() throws Exception {
        Object[] s = sentCampaign(null);
        String ann = (String) s[1];
        submitPersonal(ann, answers(personalForm(ann), "fine"));
        List<Map<String, Object>> rows = jdbc.queryForList("select payload from event_outbox");
        assertThat(rows).hasSize(1);
        String raw = (String) rows.get(0).get("payload");
        assertThat(raw).doesNotContain("ann@example.com").doesNotContain("Ann Example").doesNotContain("\"attributes\"");
        assertThat(json.readTree(raw).get("data").get("respondentId").asText()).startsWith("p-");
    }
}
