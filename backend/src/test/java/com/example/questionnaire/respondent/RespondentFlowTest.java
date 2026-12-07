package com.example.questionnaire.respondent;

import com.example.questionnaire.dto.CampaignDTO;
import com.example.questionnaire.repository.UserResponseRepository;
import com.example.questionnaire.service.CampaignService;
import com.example.questionnaire.support.TestData;
import com.example.questionnaire.survey.SurveyDocument;
import com.example.questionnaire.survey.SurveyDocument.QuestionDoc;
import com.example.questionnaire.survey.SurveyService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static com.example.questionnaire.support.TestData.OWNER;
import static com.example.questionnaire.support.TestData.q;
import static com.example.questionnaire.support.TestData.submit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class RespondentFlowTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    SurveyService surveys;
    @Autowired
    CampaignService campaigns;
    @Autowired
    UserResponseRepository responses;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ObjectMapper json;

    @BeforeEach
    void clean() {
        TestData.clean(jdbc);
    }

    CampaignDTO lunch(boolean requireLogin) {
        SurveyDocument s = TestData.published(surveys, OWNER, TestData.lunch());
        return TestData.campaign(campaigns, s.id(), OWNER, requireLogin);
    }

    JsonNode form(String token) throws Exception {
        return json.readTree(mvc.perform(get("/r/" + token + "/form")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    /** question ids by qid, option ids by qid and value, in the form a respondent loaded. */
    record Ids(Map<String, Long> q, Map<String, Map<String, Long>> o) {
        long opt(String qid, String value) {
            return o.get(qid).get(value);
        }
    }

    Ids ids(String token) throws Exception {
        Map<String, Long> q = new java.util.HashMap<>();
        Map<String, Map<String, Long>> o = new java.util.HashMap<>();
        for (JsonNode sec : form(token).get("sections")) {
            for (JsonNode n : sec.get("questions")) {
                q.put(n.get("qid").asText(), n.get("id").asLong());
                if (n.has("options")) {
                    Map<String, Long> m = new java.util.HashMap<>();
                    n.get("options").forEach(x -> m.put(x.get("value").asText(), x.get("id").asLong()));
                    o.put(n.get("qid").asText(), m);
                }
            }
        }
        return new Ids(q, o);
    }

    String lunchAnswers(String token, int option, String text) throws Exception {
        Ids i = ids(token);
        String opt = option == 0 ? "pizza" : "sushi";
        return "{\"answers\":[{\"questionId\":" + i.q().get("place") + ",\"optionId\":" + i.opt("place", opt) + "},"
                + "{\"questionId\":" + i.q().get("comments") + ",\"text\":" + new com.example.questionnaire.support.ApiHelper(mvc, json).quote(text) + "}]}";
    }

    // ---- the page, anonymous access, one submission per respondent

    @Test
    void anonymousRespondentLoadsAndSubmitsWithoutLogin() throws Exception {
        CampaignDTO c = lunch(false);
        String token = c.getShareToken();

        mvc.perform(get("/r/" + token)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("Lunch &lt;survey&gt;")))
                .andExpect(content().string(containsString("/r/assets/respond.js")))
                .andExpect(header().string("Content-Security-Policy", containsString("default-src 'none'")));
        mvc.perform(get("/r/assets/respondCore.js")).andExpect(status().isOk())
                .andExpect(content().string(containsString("/responses")));
        mvc.perform(get("/r/assets/respond.js")).andExpect(status().isOk());
        mvc.perform(get("/r/assets/render.js")).andExpect(status().isOk())
                .andExpect(content().string(containsString("renderSurvey")));
        mvc.perform(get("/r/assets/showif.js")).andExpect(status().isOk());
        mvc.perform(get("/r/assets/respond.css")).andExpect(status().isOk());
        mvc.perform(get("/r/assets/other.js")).andExpect(status().isNotFound());

        mvc.perform(get("/r/" + token + "/form")).andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Lunch <survey>"))
                .andExpect(jsonPath("$.description").value("intro of Lunch <survey>"))
                .andExpect(jsonPath("$.sections[0].questions.length()").value(2))
                .andExpect(jsonPath("$.sections[0].questions[0].type").value("SINGLE_CHOICE"))
                .andExpect(jsonPath("$.sections[0].questions[0].options[1].text").value("Sushi"))
                .andExpect(jsonPath("$.sections[0].questions[0].options[1].value").value("sushi"))
                .andExpect(jsonPath("$.sections[0].questions[1].type").value("LONG_TEXT"))
                .andExpect(content().string(not(containsString("olga"))))
                .andExpect(content().string(not(containsString("pau_owner"))));

        MvcResult r = mvc.perform(submit(token, lunchAnswers(token, 1, "fresh")))
                .andExpect(status().isCreated())
                .andExpect(cookie().exists("qr_done"))
                .andExpect(cookie().path("qr_done", "/r/" + token))
                .andReturn();
        assertThat(responses.countSubmissions(c.getId())).isEqualTo(1);
        assertThat(jdbc.queryForList("select user_id from user_responses", String.class)).allSatisfy(u -> assertThat(u).startsWith("anon:"));
        assertThat(jdbc.queryForList("select distinct submission_id from user_responses", String.class)).hasSize(1);
        assertThat(jdbc.queryForObject("select count(*) from user_responses r join survey_versions v on v.id = r.survey_version_id "
                + "where v.version_no = 1 and r.campaign_id = ?", Integer.class, c.getId())).isEqualTo(2);

        mvc.perform(submit(token, lunchAnswers(token, 0, "again")).cookie(new Cookie("qr_done", "1")))
                .andExpect(status().isConflict());
        mvc.perform(submit(token, lunchAnswers(token, 0, ""))).andExpect(status().isCreated());
        assertThat(responses.countSubmissions(c.getId())).isEqualTo(2);
        assertThat(r.getResponse().getCookie("qr_done").isHttpOnly()).isTrue();
    }

    @Test
    void oldStyleChoiceAndTextAnswersStillWork() throws Exception {
        CampaignDTO c = lunch(false);
        Ids i = ids(c.getShareToken());
        // the shape the pre-SURVEY-2 page sent: questionId + optionId, questionId + text
        mvc.perform(submit(c.getShareToken(), "{\"answers\":[{\"questionId\":" + i.q().get("place") + ",\"optionId\":" + i.opt("place", "pizza")
                + "},{\"questionId\":" + i.q().get("comments") + ",\"text\":\"ok\"}]}")).andExpect(status().isCreated());
    }

    @Test
    void unknownAndClosedTokens() throws Exception {
        mvc.perform(get("/r/AAAAAAAAAAAAAAAAAAAAAA")).andExpect(status().isNotFound());
        mvc.perform(get("/r/AAAAAAAAAAAAAAAAAAAAAA/form")).andExpect(status().isNotFound());
        mvc.perform(get("/r/not-a-token/form")).andExpect(status().isNotFound());
        mvc.perform(submit("AAAAAAAAAAAAAAAAAAAAAA", "{\"answers\":[]}")).andExpect(status().isNotFound());

        CampaignDTO c = lunch(false);
        String body = lunchAnswers(c.getShareToken(), 0, "x");
        campaigns.setOpen(c.getId(), false, OWNER);
        mvc.perform(get("/r/" + c.getShareToken())).andExpect(status().isGone());
        mvc.perform(get("/r/" + c.getShareToken() + "/form")).andExpect(status().isGone());
        mvc.perform(submit(c.getShareToken(), body)).andExpect(status().isGone());

        CampaignDTO d = lunch(false);
        d.setEndDate(LocalDateTime.now().minusMinutes(1));
        campaigns.updateCampaign(d.getId(), d, OWNER);
        mvc.perform(get("/r/" + d.getShareToken() + "/form")).andExpect(status().isGone());
    }

    @Test
    void submissionsAreValidated() throws Exception {
        CampaignDTO c = lunch(false);
        String token = c.getShareToken();
        Ids i = ids(token);
        String ok = lunchAnswers(token, 0, "x");
        mvc.perform(post("/r/" + token + "/responses").contentType(MediaType.APPLICATION_JSON).content(ok))
                .andExpect(status().isForbidden());
        mvc.perform(post("/r/" + token + "/responses").header("X-Respondent", "1")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).content("a=b")).andExpect(status().isUnsupportedMediaType());
        mvc.perform(submit(token, "{\"answers\":[{\"questionId\":" + i.q().get("comments") + ",\"text\":\"hi\"}]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(submit(token, "{\"answers\":[{\"questionId\":" + i.q().get("place") + ",\"optionId\":999999}]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(submit(token, "{\"answers\":[{\"questionId\":999999,\"text\":\"x\"}]}")).andExpect(status().isBadRequest());
        mvc.perform(submit(token, lunchAnswers(token, 0, "x".repeat(2001)))).andExpect(status().isBadRequest());
        mvc.perform(submit(token, "{\"answers\":[],\"pad\":\"" + "x".repeat(70_000) + "\"}")).andExpect(status().isPayloadTooLarge());
        mvc.perform(submit(token, "{not json")).andExpect(status().isBadRequest());
        // a single choice takes one option
        mvc.perform(submit(token, "{\"answers\":[{\"questionId\":" + i.q().get("place") + ",\"optionIds\":["
                + i.opt("place", "pizza") + "," + i.opt("place", "sushi") + "]}]}")).andExpect(status().isBadRequest());
        assertThat(responses.count()).isZero();
    }

    @Test
    void requireLoginCampaignRedirectsToLoginAndAcceptsAnyRole() throws Exception {
        CampaignDTO c = lunch(true);
        String token = c.getShareToken();
        mvc.perform(get("/r/" + token)).andExpect(status().isFound())
                .andExpect(redirectedUrl("http://localhost/oauth2/authorization/oidc"));
        mvc.perform(get("/r/" + token + "/form")).andExpect(status().isUnauthorized());
        mvc.perform(submit(token, "{\"answers\":[]}")).andExpect(status().isUnauthorized());

        RequestPostProcessor respondent = oidcLogin().authorities(new SimpleGrantedAuthority("ROLE_RESPONDENT"))
                .idToken(t -> t.subject("pau_resp").claim("preferred_username", "rita"));
        mvc.perform(get("/r/" + token).with(respondent)).andExpect(status().isOk());
        String withLogin = json.writeValueAsString(json.readTree(mvc.perform(get("/r/" + token + "/form").with(respondent))
                .andExpect(status().isOk()).andExpect(jsonPath("$.requireLogin").value(true)).andReturn().getResponse().getContentAsString()));
        assertThat(withLogin).contains("requireLogin");
        Ids i = ids2(token, respondent);
        String answers = "{\"answers\":[{\"questionId\":" + i.q().get("place") + ",\"optionId\":" + i.opt("place", "pizza") + "}]}";
        mvc.perform(submit(token, answers).with(respondent)).andExpect(status().isCreated())
                .andExpect(cookie().doesNotExist("qr_done"));
        assertThat(jdbc.queryForList("select user_id from user_responses", String.class)).allSatisfy(u -> assertThat(u).isEqualTo("user:pau_resp"));
        mvc.perform(submit(token, answers).with(respondent)).andExpect(status().isConflict());
        mvc.perform(get("/api/campaigns").with(respondent)).andExpect(status().isForbidden());
    }

    Ids ids2(String token, RequestPostProcessor who) throws Exception {
        JsonNode f = json.readTree(mvc.perform(get("/r/" + token + "/form").with(who)).andReturn().getResponse().getContentAsString());
        Map<String, Long> q = new java.util.HashMap<>();
        Map<String, Map<String, Long>> o = new java.util.HashMap<>();
        for (JsonNode n : f.get("sections").get(0).get("questions")) {
            q.put(n.get("qid").asText(), n.get("id").asLong());
            if (n.has("options")) {
                Map<String, Long> m = new java.util.HashMap<>();
                n.get("options").forEach(x -> m.put(x.get("value").asText(), x.get("id").asLong()));
                o.put(n.get("qid").asText(), m);
            }
        }
        return new Ids(q, o);
    }

    // ---- all nine question types

    SurveyDocument allTypes() {
        return TestData.doc("All types",
                q("single", "SINGLE_CHOICE", "Single", false, "A", "B"),
                q("multi", "MULTIPLE_CHOICE", "Multi", false, "X", "Y", "Z"),
                TestData.rating("rate5", "Rate 5", 5, false),
                TestData.rating("rate10", "Rate 10", 10, false),
                q("nps", "NPS", "Nps", false),
                q("short", "SHORT_TEXT", "Short", false),
                q("long", "LONG_TEXT", "Long", false),
                q("yn", "YES_NO", "Yes no", false),
                q("when", "DATE", "When", false),
                q("other", "OTHER", "Other", false, "Red", "Blue", "Something else!"));
    }

    String all(Ids i, String extra) {
        return "{\"answers\":[" + extra + "]}";
    }

    @Test
    void allQuestionTypesSubmitAndStoreTypedValues() throws Exception {
        CampaignDTO c = TestData.campaign(campaigns, TestData.published(surveys, OWNER, allTypes()).id(), OWNER, false);
        String t = c.getShareToken();
        Ids i = ids(t);
        String body = "{\"answers\":["
                + "{\"questionId\":" + i.q().get("single") + ",\"optionId\":" + i.opt("single", "b") + "},"
                + "{\"questionId\":" + i.q().get("multi") + ",\"optionIds\":[" + i.opt("multi", "x") + "," + i.opt("multi", "z") + "]},"
                + "{\"questionId\":" + i.q().get("rate5") + ",\"value\":\"4\"},"
                + "{\"questionId\":" + i.q().get("rate10") + ",\"value\":\"9\"},"
                + "{\"questionId\":" + i.q().get("nps") + ",\"value\":\"0\"},"
                + "{\"questionId\":" + i.q().get("short") + ",\"text\":\"hi\"},"
                + "{\"questionId\":" + i.q().get("long") + ",\"text\":\"a long one\"},"
                + "{\"questionId\":" + i.q().get("yn") + ",\"value\":\"yes\"},"
                + "{\"questionId\":" + i.q().get("when") + ",\"value\":\"2026-12-31\"},"
                + "{\"questionId\":" + i.q().get("other") + ",\"optionId\":" + i.opt("other", "something_else") + ",\"otherText\":\"Green\"}"
                + "]}";
        mvc.perform(submit(t, body)).andExpect(status().isCreated());

        assertThat(jdbc.queryForObject("select count(*) from user_responses", Integer.class)).isEqualTo(11); // one row per picked option
        assertThat(jdbc.queryForList("select distinct submission_id from user_responses", String.class)).hasSize(1);
        assertThat(jdbc.queryForList("select o.value_code from user_responses r join questions q on q.id = r.question_id "
                + "join answer_options o on o.id = r.selected_option_id where q.qid = 'multi'", String.class))
                .containsExactlyInAnyOrder("x", "z");
        assertThat(num("rate10")).isEqualTo(9.0);
        assertThat(num("rate5")).isEqualTo(4.0);
        assertThat(num("nps")).isEqualTo(0.0);
        assertThat(jdbc.queryForObject("select r.text_response from user_responses r join questions q on q.id = r.question_id where q.qid = 'when'", String.class))
                .isEqualTo("2026-12-31");
        assertThat(jdbc.queryForObject("select r.text_response from user_responses r join questions q on q.id = r.question_id where q.qid = 'yn'", String.class))
                .isEqualTo("yes");
        var other = jdbc.queryForMap("select r.text_response t, o.allow_other a from user_responses r join questions q on q.id = r.question_id "
                + "join answer_options o on o.id = r.selected_option_id where q.qid = 'other'");
        assertThat(other.get("T")).isEqualTo("Green");
        assertThat(other.get("A")).isEqualTo(true);
    }

    Double num(String qid) {
        return jdbc.queryForObject("select r.numeric_response from user_responses r join questions q on q.id = r.question_id where q.qid = ?", Double.class, qid);
    }

    @Test
    void typeSpecificValidation() throws Exception {
        CampaignDTO c = TestData.campaign(campaigns, TestData.published(surveys, OWNER, allTypes()).id(), OWNER, false);
        String t = c.getShareToken();
        Ids i = ids(t);
        String[][] bad = {
                {"rate5", "{\"value\":\"6\"}"}, {"rate5", "{\"value\":\"0\"}"}, {"rate10", "{\"value\":\"11\"}"},
                {"rate5", "{\"value\":\"abc\"}"}, {"nps", "{\"value\":\"11\"}"}, {"nps", "{\"value\":\"-1\"}"},
                {"when", "{\"value\":\"31/12/2026\"}"}, {"when", "{\"value\":\"2026-02-30\"}"}, {"yn", "{\"value\":\"maybe\"}"},
                {"other", "{\"optionId\":" + i.opt("other", "something_else") + "}"},
                {"other", "{\"optionId\":" + i.opt("other", "something_else") + ",\"otherText\":\"" + "x".repeat(501) + "\"}"},
                {"short", "{\"text\":\"" + "x".repeat(2001) + "\"}"},
        };
        for (String[] b : bad) {
            String body = "{\"answers\":[{\"questionId\":" + i.q().get(b[0]) + "," + b[1].substring(1) + "]}";
            mvc.perform(submit(t, body)).andExpect(status().isBadRequest());
        }
        assertThat(responses.count()).isZero();
    }

    // ---- required flags and show-if

    SurveyDocument showIfSurvey() {
        QuestionDoc q3 = TestData.showIf(q("q3", "SHORT_TEXT", "Why not?", true), "q2", "eq", "no");
        return TestData.doc("Show if", q("q1", "SHORT_TEXT", "Name", true), q("q2", "YES_NO", "Happy?", true), q3);
    }

    @Test
    void showIfHidesAQuestionAndStopsItBeingRequired() throws Exception {
        CampaignDTO c = TestData.campaign(campaigns, TestData.published(surveys, OWNER, showIfSurvey()).id(), OWNER, false);
        String t = c.getShareToken();
        Ids i = ids(t);
        String base = "{\"questionId\":" + i.q().get("q1") + ",\"text\":\"Ann\"},";
        // Q2 = yes: Q3 is hidden, so required but unanswered is fine
        mvc.perform(submit(t, "{\"answers\":[" + base + "{\"questionId\":" + i.q().get("q2") + ",\"value\":\"yes\"}]}"))
                .andExpect(status().isCreated());
        // an answer to a hidden question is refused
        mvc.perform(submit(t, "{\"answers\":[" + base + "{\"questionId\":" + i.q().get("q2") + ",\"value\":\"yes\"},"
                + "{\"questionId\":" + i.q().get("q3") + ",\"text\":\"sneaky\"}]}")).andExpect(status().isBadRequest());
        // Q2 = no: Q3 is shown and required
        mvc.perform(submit(t, "{\"answers\":[" + base + "{\"questionId\":" + i.q().get("q2") + ",\"value\":\"no\"}]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(submit(t, "{\"answers\":[" + base + "{\"questionId\":" + i.q().get("q2") + ",\"value\":\"no\"},"
                + "{\"questionId\":" + i.q().get("q3") + ",\"text\":\"too slow\"}]}")).andExpect(status().isCreated());
        assertThat(responses.countSubmissions(c.getId())).isEqualTo(2);
    }

    @Test
    void sectionsBecomePagesInTheFormJson() throws Exception {
        SurveyDocument d = TestData.doc("Pages", List.of(
                new SurveyDocument.SectionDoc(null, "One", List.of(q("a", "SHORT_TEXT", "A", false))),
                new SurveyDocument.SectionDoc(null, "Two", List.of(q("b", "SHORT_TEXT", "B", false)))));
        CampaignDTO c = TestData.campaign(campaigns, TestData.published(surveys, OWNER, d).id(), OWNER, false);
        mvc.perform(get("/r/" + c.getShareToken() + "/form")).andExpect(jsonPath("$.sections.length()").value(2))
                .andExpect(jsonPath("$.sections[1].title").value("Two"))
                .andExpect(jsonPath("$.sections[1].questions[0].qid").value("b"));
    }
}
