package com.example.questionnaire.events;

import com.example.questionnaire.support.CampaignFlowBase;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** With no EVENTS_* / WAREHOUSE_* settings nothing is recorded, and no salt is needed. */
class OutboxOffByDefaultTest extends CampaignFlowBase {

    @Test
    void nothingIsRecordedWhenEventsAndTheWarehouseAreOff() throws Exception {
        String token = campaign(CREATOR, null).get("shareToken").asText();
        mvc.perform(post("/r/" + token + "/responses").header("X-Respondent", "1").contentType(APPLICATION_JSON)
                .content(api.lunchAnswers(api.form(token), "x"))).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated());
        assertThat(jdbc.queryForObject("select count(*) from event_outbox", Integer.class)).isZero();
    }
}
