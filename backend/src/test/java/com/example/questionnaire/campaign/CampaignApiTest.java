package com.example.questionnaire.campaign;

import com.example.questionnaire.mail.FakeSmtpServer;
import com.example.questionnaire.repository.RecipientListRepository;
import com.example.questionnaire.support.ApiHelper;
import com.example.questionnaire.support.TestData;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A campaign is a published survey version sent to a list: creation rules, pinning, list, invites, webhook. */
@SpringBootTest
@AutoConfigureMockMvc
class CampaignApiTest {

    static final FakeSmtpServer SMTP;

    static {
        try {
            SMTP = new FakeSmtpServer();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("app.mail.host", () -> "127.0.0.1");
        r.add("app.mail.port", SMTP::port);
        r.add("app.mail.tls", () -> "none");
        r.add("app.mail.from", () -> "surveys@example.com");
        r.add("app.webhooks.allowed-hosts", () -> "hooks.example.org");
        r.add("app.webhooks.secret", () -> "s3cret");
    }

    @AfterAll
    static void stop() throws IOException {
        SMTP.close();
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    RecipientListRepository lists;

    static RequestPostProcessor user(String sub, String name, String role) {
        return oidcLogin().authorities(new SimpleGrantedAuthority("ROLE_" + role.toUpperCase()))
                .idToken(t -> t.subject(sub).claim("preferred_username", name).claim("roles", List.of(role)));
    }

    static final RequestPostProcessor CREATOR = user("pau_creator", "carol", "creator");
    static final RequestPostProcessor OTHER = user("pau_creator2", "dave", "creator");
    static final RequestPostProcessor ADMIN = user("pau_admin", "chris", "admin");

    ApiHelper api;

    @BeforeEach
    void clean() {
        TestData.clean(jdbc);
        lists.deleteAll();
        SMTP.clear();
        api = new ApiHelper(mvc, json);
    }

    @Test
    void aCampaignNeedsAPublishedSurvey() throws Exception {
        long draft = api.draftSurvey(CREATOR, ApiHelper.LUNCH);
        mvc.perform(post("/api/campaigns").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"surveyId\":" + draft + "}")).andExpect(status().isConflict());
        mvc.perform(post("/api/campaigns").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/campaigns").with(OTHER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"surveyId\":" + draft + "}")).andExpect(status().isNotFound());
        mvc.perform(post("/api/campaigns").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"surveyId\":999999}")).andExpect(status().isNotFound());
    }

    @Test
    void creationPinsTheVersionGeneratesAUniqueToken() throws Exception {
        long survey = api.publishedSurvey(CREATOR, ApiHelper.LUNCH);
        JsonNode a = api.campaign(CREATOR, survey, "\"name\":\"Wave 1\"");
        JsonNode b = api.campaign(CREATOR, survey, null);
        assertThat(a.get("name").asText()).isEqualTo("Wave 1");
        assertThat(b.get("name").asText()).isEqualTo("Lunch"); // defaults to the survey's title
        assertThat(a.get("surveyVersion").asInt()).isEqualTo(1);
        assertThat(a.get("surveyId").asLong()).isEqualTo(survey);
        assertThat(a.get("active").asBoolean()).isTrue();
        assertThat(a.get("shareUrl").asText()).startsWith("https://survey.example.test/r/");
        Set<String> tokens = new HashSet<>(List.of(a.get("shareToken").asText(), b.get("shareToken").asText()));
        assertThat(tokens).hasSize(2).allMatch(t -> t.matches("[A-Za-z0-9_-]{22}"));
        // two campaigns of one survey: a survey is sent more than once
        mvc.perform(get("/api/campaigns").with(CREATOR)).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get("/api/campaigns").with(OTHER)).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/surveys").with(CREATOR)).andExpect(jsonPath("$[0].campaigns").value(2));
    }

    @Test
    void closeOpenRotateAndUpgrade() throws Exception {
        JsonNode c = api.lunchCampaign(CREATOR, null);
        long id = c.get("id").asLong();
        String token = c.get("shareToken").asText();
        mvc.perform(post("/api/campaigns/" + id + "/share/close").with(CREATOR).with(csrf())).andExpect(jsonPath("$.open").value(false));
        mvc.perform(get("/r/" + token + "/form")).andExpect(status().isGone());
        mvc.perform(post("/api/campaigns/" + id + "/share/open").with(CREATOR).with(csrf())).andExpect(jsonPath("$.open").value(true));
        mvc.perform(get("/r/" + token + "/form")).andExpect(status().isOk());

        String rotated = json.readTree(mvc.perform(post("/api/campaigns/" + id + "/share/rotate").with(CREATOR).with(csrf()))
                .andReturn().getResponse().getContentAsString()).get("token").asText();
        assertThat(rotated).isNotEqualTo(token);
        mvc.perform(get("/r/" + token + "/form")).andExpect(status().isNotFound());
        mvc.perform(get("/r/" + rotated + "/form")).andExpect(status().isOk());

        // upgrade to a version that isn't there / isn't published
        mvc.perform(post("/api/campaigns/" + id + "/upgrade").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":7}")).andExpect(status().isNotFound());
        long survey = c.get("surveyId").asLong();
        mvc.perform(post("/api/surveys/" + survey + "/versions").with(CREATOR).with(csrf())).andExpect(status().isOk());
        mvc.perform(post("/api/campaigns/" + id + "/upgrade").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":2}")).andExpect(status().isConflict());
        mvc.perform(post("/api/surveys/" + survey + "/publish").with(CREATOR).with(csrf())).andExpect(status().isOk());
        mvc.perform(get("/api/campaigns/" + id).with(CREATOR)).andExpect(jsonPath("$.newerVersionAvailable").value(2));
        mvc.perform(post("/api/campaigns/" + id + "/upgrade").with(CREATOR).with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.surveyVersion").value(2)).andExpect(jsonPath("$.newerVersionAvailable").doesNotExist());
    }

    @Test
    void invitesGoOnlyToTheListMembersWithTheCampaignLinkAndAreCounted() throws Exception {
        long list = json.readTree(mvc.perform(post("/api/recipient-lists").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"wave\",\"members\":[\"a@example.com\",\"b@example.com\"]}")).andReturn().getResponse().getContentAsString())
                .get("id").asLong();
        long otherList = json.readTree(mvc.perform(post("/api/recipient-lists").with(OTHER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"theirs\",\"members\":[\"x@example.com\"]}")).andReturn().getResponse().getContentAsString())
                .get("id").asLong();
        long survey = api.publishedSurvey(CREATOR, ApiHelper.LUNCH);
        mvc.perform(post("/api/campaigns").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"surveyId\":" + survey + ",\"recipientListId\":" + otherList + "}")).andExpect(status().isNotFound());
        JsonNode c = api.campaign(CREATOR, survey, "\"recipientListId\":" + list);
        assertThat(c.get("recipientListId").asLong()).isEqualTo(list);
        long id = c.get("id").asLong();

        // no addresses given: the campaign's own list is used
        mvc.perform(post("/api/campaigns/" + id + "/invites").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sent").value(2));
        assertThat(SMTP.messages()).hasSize(2);
        assertThat(SMTP.messages().stream().flatMap(m -> m.to().stream())).containsExactlyInAnyOrder("a@example.com", "b@example.com");
        String link = "https://survey.example.test/r/" + c.get("shareToken").asText();
        assertThat(SMTP.messages()).allSatisfy(m -> assertThat(m.data()).contains(link));
        mvc.perform(get("/api/campaigns/" + id).with(CREATOR)).andExpect(jsonPath("$.invitesSent").value(2))
                .andExpect(jsonPath("$.responseCount").value(0));

        // answer: responded count goes up
        mvc.perform(TestData.submit(c.get("shareToken").asText(), api.lunchAnswers(api.form(c.get("shareToken").asText()), "hi"))).andExpect(status().isCreated());
        mvc.perform(get("/api/campaigns/" + id).with(CREATOR)).andExpect(jsonPath("$.responseCount").value(1));
        // someone else's campaign can't be invited from
        mvc.perform(post("/api/campaigns/" + id + "/invites").with(OTHER).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void webhookUrlIsValidatedAgainstTheAllowlist() throws Exception {
        long survey = api.publishedSurvey(CREATOR, ApiHelper.LUNCH);
        for (String bad : List.of("http://169.254.169.254/x", "https://evil.example.com/x", "ftp://hooks.example.org/x")) {
            mvc.perform(post("/api/campaigns").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"surveyId\":" + survey + ",\"webhookUrl\":\"" + bad + "\"}")).andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/campaigns").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"surveyId\":" + survey + ",\"webhookUrl\":\"https://hooks.example.org/in\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.webhookUrl").value("https://hooks.example.org/in"))
                .andExpect(jsonPath("$.webhookEvents[0]").value("response.created"));
        assertThat(jdbc.queryForObject("select count(*) from campaigns", Integer.class)).isEqualTo(1);
    }

    @Test
    void updateKeepsWebhookAndOnlyAdminsDelete() throws Exception {
        JsonNode c = api.lunchCampaign(CREATOR, "\"webhookUrl\":\"https://hooks.example.org/in\"");
        long id = c.get("id").asLong();
        mvc.perform(put("/api/campaigns/" + id).with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Renamed\",\"requireLogin\":true}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Renamed")).andExpect(jsonPath("$.requireLogin").value(true))
                .andExpect(jsonPath("$.webhookUrl").value("https://hooks.example.org/in"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/campaigns/" + id).with(CREATOR).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/campaigns/" + id).with(ADMIN).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/surveys/" + c.get("surveyId").asLong()).with(CREATOR)).andExpect(status().isOk());
    }
}
