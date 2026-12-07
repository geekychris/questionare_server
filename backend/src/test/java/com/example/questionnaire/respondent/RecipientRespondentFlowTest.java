package com.example.questionnaire.respondent;

import com.example.questionnaire.support.CampaignFlowBase;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

/** The personal link /r/k/{token} end to end: no session, resume, one submission, edits, expiry. */
class RecipientRespondentFlowTest extends CampaignFlowBase {

    static final String PEOPLE = "name,email,segment,role\nAnn,ann@example.com,beta,dev\nBob,bob@example.com,gamma,ops\n";

    /** A campaign with both people invited; returns {campaignId, annToken, bobToken}. */
    record Setup(long id, String ann, String bob, JsonNode campaign) { }

    Setup setup(String extra) throws Exception {
        JsonNode list = importList(CREATOR, "People", PEOPLE);
        JsonNode c = campaign(CREATOR, extra);
        long id = c.get("id").asLong();
        sync(CREATOR, id, list.get("list").get("id").asLong());
        send(CREATOR, id, "invite");
        assertThat(drain()).isEqualTo(2);
        return new Setup(id, tokenSentTo("ann@example.com"), tokenSentTo("bob@example.com"), c);
    }

    @Test
    void personalLinkWorksWithoutAnySessionAndBindsTheResponseToTheRecipient() throws Exception {
        Setup s = setup("\"carryAttributes\":true");
        mvc.perform(get("/r/k/" + s.ann())).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("Content-Security-Policy", containsString("default-src 'none'")))
                .andExpect(content().string(containsString("data-base=\"/r/k/" + s.ann() + "\"")));
        JsonNode form = personalForm(s.ann());
        assertThat(form.get("resume").get("submitted").asBoolean()).isFalse();
        assertThat(form.get("title").asText()).isEqualTo("Lunch");

        submitPersonal(s.ann(), answers(form, "great")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.thankYou.title").value("Thank you!"));

        Map<String, Object> row = jdbc.queryForMap("select user_id, recipient_id from user_responses limit 1");
        long rid = jdbc.queryForObject("select id from campaign_recipients where email='ann@example.com'", Long.class);
        assertThat(row.get("user_id")).isEqualTo("rcpt:" + rid);
        assertThat(((Number) row.get("recipient_id")).longValue()).isEqualTo(rid);
        assertThat(jdbc.queryForObject("select status from campaign_recipients where id=?", String.class, rid)).isEqualTo("RESPONDED");

        // one submission per link
        submitPersonal(s.ann(), answers(form, "again")).andExpect(status().isConflict());
        // the other person is unaffected
        assertThat(jdbc.queryForObject("select status from campaign_recipients where email='bob@example.com'", String.class)).isEqualTo("INVITED");

        // attributes are carried into the export, the pseudonym replaces the person, the email never appears
        String csv = mvc.perform(get("/api/campaigns/" + s.id() + "/export").with(CREATOR)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(csv).contains("attr_role,attr_segment").contains("r-" + rid).contains("dev,beta");
        assertThat(csv).doesNotContain("ann@example.com").doesNotContain("Ann");
        mvc.perform(get("/api/campaigns/" + s.id() + "/tracking").with(CREATOR)).andExpect(status().isOk())
                .andExpect(jsonPath("$.responded").value(1)).andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.invited").value(2));
    }

    @Test
    void attributesAreNotCarriedWhenTheFlagIsOff() throws Exception {
        Setup s = setup(null);
        submitPersonal(s.ann(), answers(personalForm(s.ann()), "x")).andExpect(status().isCreated());
        String csv = mvc.perform(get("/api/campaigns/" + s.id() + "/export").with(CREATOR)).andReturn().getResponse().getContentAsString();
        assertThat(csv).doesNotContain("attr_").doesNotContain("beta").contains("r-");
        String labels = mvc.perform(get("/api/campaigns/" + s.id() + "/export?format=labelhive").with(CREATOR)).andReturn().getResponse().getContentAsString();
        assertThat(labels).doesNotContain("attributes");
    }

    @Test
    void draftIsSavedAndResumedAndClearedOnSubmit() throws Exception {
        Setup s = setup(null);
        JsonNode form = personalForm(s.ann());
        JsonNode q = form.get("sections").get(0).get("questions");
        String draft = "{\"answers\":[{\"questionId\":" + q.get(1).get("id") + ",\"text\":\"half way\"}]}";
        saveDraft(s.ann(), draft).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select status from campaign_recipients where email='ann@example.com'", String.class)).isEqualTo("STARTED");

        JsonNode again = personalForm(s.ann());
        assertThat(again.get("resume").get("answers").get(0).get("text").asText()).isEqualTo("half way");
        // another recipient's link does not show it
        assertThat(personalForm(s.bob()).get("resume").has("answers")).isFalse();
        // a draft for a question of another survey is refused; so is an oversized one
        saveDraft(s.ann(), "{\"answers\":[{\"questionId\":999999,\"text\":\"x\"}]}").andExpect(status().isBadRequest());
        saveDraft(s.ann(), "{\"answers\":[{\"questionId\":" + q.get(1).get("id") + ",\"text\":\"" + "x".repeat(70_000) + "\"}]}")
                .andExpect(status().isPayloadTooLarge());

        submitPersonal(s.ann(), answers(form, "done")).andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("select draft_json from campaign_recipients where email='ann@example.com'", String.class)).isNull();
        // answered and no edits allowed: the form says so, drafts are refused
        assertThat(personalForm(s.ann()).get("resume").get("submitted").asBoolean()).isTrue();
        saveDraft(s.ann(), draft).andExpect(status().isConflict());
    }

    @Test
    void allowEditReplacesTheRowsKeepingTheSubmissionId() throws Exception {
        Setup s = setup("\"allowEdit\":true");
        JsonNode form = personalForm(s.ann());
        submitPersonal(s.ann(), answers(form, "first")).andExpect(status().isCreated());
        String sid = jdbc.queryForObject("select distinct submission_id from user_responses", String.class);

        JsonNode editable = personalForm(s.ann());
        assertThat(editable.get("resume").get("submitted").asBoolean()).isTrue();
        assertThat(editable.get("resume").get("allowEdit").asBoolean()).isTrue();
        assertThat(editable.get("resume").get("answers")).hasSize(2);

        submitPersonal(s.ann(), answers(form, "second")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("updated"));
        assertThat(jdbc.queryForObject("select count(distinct submission_id) from user_responses", Long.class)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select distinct submission_id from user_responses", String.class)).isEqualTo(sid);
        assertThat(jdbc.queryForList("select text_response from user_responses where text_response is not null", String.class)).containsExactly("second");
        assertThat(jdbc.queryForObject("select count(*) from user_responses where updated_at is not null", Long.class)).isEqualTo(2L);
        String csv = mvc.perform(get("/api/campaigns/" + s.id() + "/export").with(CREATOR)).andReturn().getResponse().getContentAsString();
        assertThat(csv).contains("edited_at");
    }

    @Test
    void afterTheEndDateTheLinkAnswers410() throws Exception {
        Setup s = setup("\"allowEdit\":true");
        jdbc.update("update campaigns set end_date = ? where id = ?", java.time.LocalDateTime.now().minusMinutes(1), s.id());
        mvc.perform(get("/r/k/" + s.ann())).andExpect(status().isGone());
        mvc.perform(get("/r/k/" + s.ann() + "/form")).andExpect(status().isGone());
        submitPersonal(s.ann(), answers(json.readTree("{\"sections\":[{\"questions\":[{\"id\":1,\"options\":[{\"id\":1}]},{\"id\":2}]}]}"), "late"))
                .andExpect(status().isGone());
        // the owner can close the campaign explicitly as well
        jdbc.update("update campaigns set end_date = null where id = ?", s.id());
        mvc.perform(post("/api/campaigns/" + s.id() + "/share/close").with(CREATOR).with(csrf())).andExpect(status().isOk());
        mvc.perform(get("/r/k/" + s.bob() + "/form")).andExpect(status().isGone());
    }

    @Test
    void unknownTokensAndTokensOfOtherCampaignsAre404() throws Exception {
        Setup a = setup(null);
        mvc.perform(get("/r/k/" + "A".repeat(22) + "/form")).andExpect(status().isNotFound());
        mvc.perform(get("/r/k/short/form")).andExpect(status().isNotFound());
        // the token of recipient (campaign A) opens only campaign A's survey
        JsonNode other = campaign(CREATOR, "\"name\":\"B\"");
        assertThat(other.get("id").asLong()).isNotEqualTo(a.id());
        JsonNode form = personalForm(a.ann());
        String answersForA = answers(form, "x");
        submitPersonal(a.ann(), answersForA).andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("select count(distinct campaign_id) from user_responses", Long.class)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select campaign_id from user_responses limit 1", Long.class)).isEqualTo(a.id());
        // an unsubscribe token is not a survey token
        String unsub = unsubTokenSentTo("bob@example.com");
        mvc.perform(get("/r/k/" + unsub + "/form")).andExpect(status().isNotFound());
    }

    @Test
    void mutatingCallsNeedTheHeaderAndJson() throws Exception {
        Setup s = setup(null);
        mvc.perform(post("/r/k/" + s.ann() + "/responses").contentType(MediaType.APPLICATION_JSON).content("{\"answers\":[]}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/r/k/" + s.ann() + "/responses").header("X-Respondent", "1").contentType(MediaType.TEXT_PLAIN).content("x"))
                .andExpect(status().isUnsupportedMediaType());
    }

    @Test
    void thankYouTextIsServedAsDataAndDefaultsApply() throws Exception {
        Setup s = setup("\"thankYouTitle\":\"Cheers <b>\",\"thankYouBody\":\"<script>x</script> bye\"");
        mvc.perform(get("/r/k/" + s.ann() + "/thanks")).andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Cheers <b>")).andExpect(jsonPath("$.body").value("<script>x</script> bye"))
                .andExpect(header().string("Content-Type", containsString("application/json")));
    }
}
