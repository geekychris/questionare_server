package com.example.questionnaire.events;

import com.example.questionnaire.support.CampaignFlowBase;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Flow tests with response events on, no bus configured (rows stay UNPUBLISHED) and a fixed pseudonym salt. */
@TestPropertySource(properties = {"app.events.enabled=true", "app.pseudonym.salt=test-salt-for-events", "app.warehouse.lag-seconds=0"})
public abstract class EventsFlowBase extends CampaignFlowBase {

    public static final String PEOPLE = "name,email,segment,role\nAnn Example,ann@example.com,beta,dev\nBob Example,bob@example.com,gamma,ops\n";

    /** Submits the lunch survey through the anonymous open link. */
    protected void submitOpen(String token, String text) throws Exception {
        JsonNode form = api.form(token);
        mvc.perform(post("/r/" + token + "/responses").header("X-Respondent", "1")
                .contentType(MediaType.APPLICATION_JSON).content(api.lunchAnswers(form, text))).andExpect(status().isCreated());
    }

    /** A campaign sent to two people; returns {campaignId, annToken, bobToken}. */
    protected Object[] sentCampaign(String extra) throws Exception {
        JsonNode list = importList(CREATOR, "People", PEOPLE);
        JsonNode c = campaign(CREATOR, extra);
        long id = c.get("id").asLong();
        sync(CREATOR, id, list.get("list").get("id").asLong());
        send(CREATOR, id, "invite");
        assertThat(drain()).isEqualTo(2);
        return new Object[]{id, tokenSentTo("ann@example.com"), tokenSentTo("bob@example.com")};
    }
}
