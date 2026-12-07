package com.example.questionnaire.lists;

import com.example.questionnaire.support.CampaignFlowBase;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The opt-out list and where it is honoured: sync, the delivery worker, the legacy invite call, every list. */
class SuppressionApiTest extends CampaignFlowBase {

    @Autowired
    SuppressionService suppressions;

    static final String PEOPLE = "name,email\nAnn,ann@example.com\nBob,bob@example.com\n";

    void suppress(String email) throws Exception {
        mvc.perform(post("/api/suppressions").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"reason\":\"asked\"}")).andExpect(status().is2xxSuccessful());
    }

    @Test
    void addAndLookupAreCaseInsensitiveAndIdempotent() throws Exception {
        mvc.perform(post("/api/suppressions").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"Ann@Example.com\"}")).andExpect(status().isCreated()).andExpect(jsonPath("$.created").value(true));
        mvc.perform(post("/api/suppressions").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"ANN@example.COM\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.created").value(false));
        assertThat(suppressions.isSuppressed("ann@example.com")).isTrue();
        assertThat(suppressions.isSuppressed(" ANN@EXAMPLE.COM ")).isTrue();
        assertThat(suppressions.isSuppressed("bob@example.com")).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from email_suppressions", Long.class)).isEqualTo(1L);
        mvc.perform(post("/api/suppressions").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"nope\"}")).andExpect(status().isBadRequest());
    }

    @Test
    void onlyAnAdminListsOrRemoves() throws Exception {
        suppress("ann@example.com");
        mvc.perform(get("/api/suppressions").with(CREATOR)).andExpect(status().isForbidden());
        mvc.perform(delete("/api/suppressions/ann@example.com").with(CREATOR).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get("/api/suppressions").with(ADMIN)).andExpect(status().isOk()).andExpect(jsonPath("$[0].email").value("ann@example.com"));
        mvc.perform(delete("/api/suppressions/ann@example.com").with(ADMIN).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(delete("/api/suppressions/ann@example.com").with(ADMIN).with(csrf())).andExpect(status().isNotFound());
        assertThat(suppressions.isSuppressed("ann@example.com")).isFalse();
    }

    @Test
    void syncMarksSuppressedAddressesAndTheyAreNeverMailed() throws Exception {
        suppress("ANN@example.com");
        JsonNode list = importList(CREATOR, "People", PEOPLE);
        assertThat(list.get("list").get("members").get(0).get("optedOut").asBoolean()).isTrue();
        long c = campaign(CREATOR, null).get("id").asLong();
        JsonNode r = sync(CREATOR, c, list.get("list").get("id").asLong());
        assertThat(r.get("added").asInt()).isEqualTo(2);
        assertThat(r.get("optedOut").asInt()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select status from campaign_recipients where email='ann@example.com'", String.class)).isEqualTo("OPTED_OUT");
        send(CREATOR, c, "invite");
        assertThat(drain()).isEqualTo(1);
        assertThat(SMTP.messages()).hasSize(1);
        assertThat(SMTP.messages().get(0).to().toString()).contains("bob@example.com");
    }

    @Test
    void anOptOutInOneListIsHonouredWhenSendingAnother() throws Exception {
        JsonNode a = importList(CREATOR, "A", PEOPLE);
        JsonNode b = importList(OTHER, "B", "email,name\nann@example.com,Ann again\ncat@example.com,Cat\n");
        long c1 = campaign(CREATOR, null).get("id").asLong();
        sync(CREATOR, c1, a.get("list").get("id").asLong());
        send(CREATOR, c1, "invite");
        drain();
        mvc.perform(post("/r/u/" + unsubTokenSentTo("ann@example.com"))).andExpect(status().isOk());
        SMTP.clear();

        long c2 = campaign(OTHER, "\"name\":\"Other owner's campaign\"").get("id").asLong();
        JsonNode r = sync(OTHER, c2, b.get("list").get("id").asLong());
        assertThat(r.get("optedOut").asInt()).isEqualTo(1);
        send(OTHER, c2, "invite");
        drain();
        assertThat(SMTP.messages()).hasSize(1);
        assertThat(SMTP.messages().get(0).to().toString()).contains("cat@example.com");
    }

    @Test
    void anAddressSuppressedAfterQueueingIsSkippedByTheWorker() throws Exception {
        long list = importList(CREATOR, "People", PEOPLE).get("list").get("id").asLong();
        long c = campaign(CREATOR, null).get("id").asLong();
        sync(CREATOR, c, list);
        send(CREATOR, c, "invite");
        suppress("bob@example.com"); // after queueing, before the worker runs
        drain();
        assertThat(SMTP.messages()).hasSize(1);
        assertThat(jdbc.queryForObject("select status from mail_deliveries where to_email='bob@example.com'", String.class)).isEqualTo("SKIPPED_OPTOUT");
    }

    @Test
    void theLegacyInviteCallReportsOptedOutAddressesPerAddress() throws Exception {
        suppress("ann@example.com");
        long c = campaign(CREATOR, null).get("id").asLong();
        JsonNode out = body(mvc.perform(post("/api/campaigns/" + c + "/invites").with(CREATOR).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"to\":\"ann@example.com, bob@example.com\"}")).andExpect(status().isOk()));
        assertThat(out.get("sent").asInt()).isEqualTo(1);
        assertThat(out.get("results").get(0).get("error").asText()).contains("opted out");
        assertThat(SMTP.messages()).hasSize(1);
    }
}
