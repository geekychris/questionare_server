package com.example.questionnaire.events;

import com.example.questionnaire.respondent.RespondentService;
import com.example.questionnaire.respondent.Submission;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OutboxRecordingTest extends EventsFlowBase {

    @Autowired RespondentService respondents;
    @Autowired PlatformTransactionManager txm;

    JsonNode event(Map<String, Object> row) throws Exception {
        return json.readTree((String) row.get("payload"));
    }

    @Test
    void openLinkSubmitRecordsOneAnonymousEventWithNoBus() throws Exception {
        String token = campaign(CREATOR, null).get("shareToken").asText();
        submitOpen(token, "because");
        List<Map<String, Object>> rows = jdbc.queryForList("select * from event_outbox");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("status")).isEqualTo("UNPUBLISHED"); // no bus: kept for the warehouse sink
        JsonNode e = event(rows.get(0));
        assertThat(e.get("specversion").asText()).isEqualTo("1.0");
        assertThat(e.get("type").asText()).isEqualTo("survey.response.submitted");
        assertThat(e.get("data").get("respondentId").isNull()).isTrue();
        assertThat(e.get("data").get("answers").get("why").asText()).isEqualTo("because");
        assertThat(e.get("id").asText()).isEqualTo(ResponseEventFactory.eventId(e.get("subject").asText(), 1));
    }

    @Test
    void personalLinkEventCarriesAPseudonymAndNeverTheEmailOrName() throws Exception {
        Object[] s = sentCampaign("\"carryAttributes\":true");
        String ann = (String) s[1];
        submitPersonal(ann, answers(personalForm(ann), "fine")).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated());
        Map<String, Object> row = jdbc.queryForMap("select * from event_outbox");
        JsonNode e = event(row);
        assertThat(e.get("data").get("respondentId").asText()).matches("p-[0-9a-f]{32}");
        assertThat(e.get("data").get("attributes").get("segment").asText()).isEqualTo("beta");
        String raw = (String) row.get("payload");
        assertThat(raw).doesNotContain("ann@example.com").doesNotContain("Ann").doesNotContain("Example").doesNotContain("pau_");
        long rid = jdbc.queryForObject("select id from campaign_recipients where email='ann@example.com'", Long.class);
        assertThat(raw).doesNotContain("r-" + rid).doesNotContain("rcpt:");
    }

    @Test
    void attributesAreOmittedWhenTheCampaignDoesNotCarryThem() throws Exception {
        Object[] s = sentCampaign(null);
        String ann = (String) s[1];
        submitPersonal(ann, answers(personalForm(ann), "fine")).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated());
        JsonNode e = event(jdbc.queryForMap("select * from event_outbox"));
        assertThat(e.get("data").has("attributes")).isFalse();
        assertThat(e.get("data").get("respondentId").asText()).startsWith("p-");
    }

    @Test
    void anEditAddsRevisionTwoUnderTheSameResponseId() throws Exception {
        Object[] s = sentCampaign("\"allowEdit\":true");
        String ann = (String) s[1];
        submitPersonal(ann, answers(personalForm(ann), "first")).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated());
        submitPersonal(ann, answers(personalForm(ann), "second")).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        List<Map<String, Object>> rows = jdbc.queryForList("select * from event_outbox order by seq");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("submission_id")).isEqualTo(rows.get(1).get("submission_id"));
        assertThat(rows.get(0).get("event_id")).isNotEqualTo(rows.get(1).get("event_id"));
        JsonNode second = event(rows.get(1));
        assertThat(second.get("data").get("revision").asInt()).isEqualTo(2);
        assertThat(second.get("data").get("answers").get("why").asText()).isEqualTo("second");
        assertThat(second.get("data").get("editedAt").isNull()).isFalse();
    }

    @Test
    void theEventIsStoredInTheResponsesTransactionSoARollbackTakesBothAway() throws Exception {
        Object[] s = sentCampaign(null);
        String ann = (String) s[1];
        Submission submission = json.readValue(answers(personalForm(ann), "x"), Submission.class);
        TransactionTemplate tx = new TransactionTemplate(txm);
        assertThatThrownBy(() -> tx.execute(st -> {
            respondents.submitPersonal(ann, submission);
            assertThat(jdbc.queryForObject("select count(*) from event_outbox", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("select count(*) from user_responses", Integer.class)).isGreaterThan(0);
            throw new IllegalStateException("boom");
        })).hasMessage("boom");
        assertThat(jdbc.queryForObject("select count(*) from event_outbox", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from user_responses", Integer.class)).isZero();
    }
}
