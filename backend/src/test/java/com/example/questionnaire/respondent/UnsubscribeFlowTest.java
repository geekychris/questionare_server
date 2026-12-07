package com.example.questionnaire.respondent;

import com.example.questionnaire.support.CampaignFlowBase;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class UnsubscribeFlowTest extends CampaignFlowBase {

    String invite() throws Exception {
        long list = importList(CREATOR, "People", "name,email\nAnn,ann@example.com\nBob,bob@example.com\n").get("list").get("id").asLong();
        long c = campaign(CREATOR, null).get("id").asLong();
        sync(CREATOR, c, list);
        send(CREATOR, c, "invite");
        drain();
        return unsubTokenSentTo("ann@example.com");
    }

    @Test
    void everyMessageCarriesTheUnsubscribeLinkAndTheListUnsubscribeHeaders() throws Exception {
        String token = invite();
        var m = SMTP.messages().get(0);
        assertThat(m.data()).contains("/r/u/" + token);
        assertThat(m.data()).containsPattern("(?m)^List-Unsubscribe: <https://survey\\.example\\.test/r/u/[A-Za-z0-9_-]{22}>");
        assertThat(m.data()).contains("List-Unsubscribe-Post: List-Unsubscribe=One-Click");
        // the personal link and the unsubscribe link are different tokens
        assertThat(tokenSentTo("ann@example.com")).isNotEqualTo(token);
    }

    @Test
    void getChangesNothingPostRecordsAndIsIdempotent() throws Exception {
        String token = invite();
        mvc.perform(get("/r/u/" + token)).andExpect(status().isOk()).andExpect(content().string(containsString("<form method=post")))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Content-Security-Policy", containsString("default-src 'none'")));
        assertThat(jdbc.queryForObject("select count(*) from email_suppressions", Long.class)).isZero();

        mvc.perform(post("/r/u/" + token)).andExpect(status().isOk()).andExpect(content().string(containsString("Unsubscribed")));
        mvc.perform(post("/r/u/" + token)).andExpect(status().isOk());
        assertThat(jdbc.queryForList("select email from email_suppressions", String.class)).containsExactly("ann@example.com");
        assertThat(jdbc.queryForObject("select status from campaign_recipients where email='ann@example.com'", String.class)).isEqualTo("OPTED_OUT");
        assertThat(jdbc.queryForObject("select status from campaign_recipients where email='bob@example.com'", String.class)).isEqualTo("INVITED");
    }

    @Test
    void theMailAppsOneClickPostWorksWithoutAnyTokenOrHeader() throws Exception {
        String token = invite();
        mvc.perform(post("/r/u/" + token).contentType(MediaType.APPLICATION_FORM_URLENCODED).content("List-Unsubscribe=One-Click"))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select count(*) from email_suppressions", Long.class)).isEqualTo(1L);
    }

    @Test
    void wrongOrMalformedTokensAre404() throws Exception {
        invite();
        mvc.perform(get("/r/u/" + "B".repeat(22))).andExpect(status().isNotFound());
        mvc.perform(post("/r/u/" + "B".repeat(22))).andExpect(status().isNotFound());
        mvc.perform(post("/r/u/short")).andExpect(status().isNotFound());
        // a survey token is not an unsubscribe token
        mvc.perform(post("/r/u/" + tokenSentTo("ann@example.com"))).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("select count(*) from email_suppressions", Long.class)).isZero();
    }
}
