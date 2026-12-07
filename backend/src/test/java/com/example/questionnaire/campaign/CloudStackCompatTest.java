package com.example.questionnaire.campaign;

import com.example.questionnaire.mail.FakeSmtpServer;
import com.example.questionnaire.repository.RecipientListRepository;
import com.example.questionnaire.support.TestData;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The cloud-stack questionnaire functions (deploy/questionnaire/functions) still call the pre-SURVEY-2 API.
 * The bodies in src/test/resources/cloudstack are what survey-create builds; the GETs are exactly those of
 * survey-results. A cloud-stack ticket moves the functions to the new API; until then these must keep working.
 */
@SpringBootTest
@AutoConfigureMockMvc
class CloudStackCompatTest {

    static final String TOKEN = "cloudstack-faas-token-0123456789";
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
        r.add("app.api-tokens", () -> "faas=" + TOKEN);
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

    static final RequestPostProcessor FAAS = req -> {
        req.addHeader("Authorization", "Bearer " + TOKEN);
        return req;
    };

    static RequestPostProcessor user(String sub, String name, String role) {
        return oidcLogin().authorities(new SimpleGrantedAuthority("ROLE_" + role.toUpperCase()))
                .idToken(t -> t.subject(sub).claim("preferred_username", name).claim("roles", List.of(role)));
    }

    static final RequestPostProcessor CREATOR = user("pau_creator", "carol", "creator");
    static final RequestPostProcessor OTHER = user("pau_creator2", "dave", "creator");
    static final RequestPostProcessor ADMIN = user("pau_admin", "chris", "admin");
    static final RequestPostProcessor NO_ROLE = user("pau_nobody", "nina", "viewer");

    @BeforeEach
    void clean() {
        TestData.clean(jdbc);
        lists.deleteAll();
        SMTP.clear();
    }

    static String fixture(String name) throws IOException {
        return new ClassPathResource("cloudstack/" + name + ".json").getContentAsString(StandardCharsets.UTF_8);
    }

    JsonNode create(RequestPostProcessor who, String body) throws Exception {
        return json.readTree(mvc.perform(post("/api/campaigns").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
    }

    @Test
    void surveyCreateExamples() throws Exception {
        JsonNode lunch = create(FAAS, fixture("survey-create-lunch"));
        // the fields survey-create reads: id, shareUrl, webhookUrl
        assertThat(lunch.get("id").asLong()).isPositive();
        assertThat(lunch.get("shareUrl").asText()).startsWith("https://survey.example.test/r/");
        assertThat(lunch.has("webhookUrl")).isTrue();
        assertThat(lunch.get("title").asText()).isEqualTo("Lunch on Friday?");
        assertThat(lunch.get("active").asBoolean()).isTrue();
        assertThat(lunch.get("requireLogin").asBoolean()).isFalse();
        JsonNode q = lunch.get("questions").get(0);
        assertThat(q.get("type").asText()).isEqualTo("SINGLE_CHOICE");
        assertThat(q.get("options")).hasSize(2);
        assertThat(q.get("options").get(0).get("text").asText()).isEqualTo("Yes");

        // a published v1 survey, the campaign pinned to it, owned by the api token
        assertThat(jdbc.queryForObject("select status from survey_versions where version_no = 1", String.class)).isEqualTo("PUBLISHED");
        assertThat(jdbc.queryForObject("select count(*) from surveys", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select owner_sub from campaigns", String.class)).isEqualTo("api:faas");
        assertThat(jdbc.queryForObject("select count(*) from campaigns c join survey_versions v on v.id = c.survey_version_id", Integer.class)).isEqualTo(1);

        // the link serves a form
        String token = lunch.get("shareToken").asText();
        mvc.perform(get("/r/" + token + "/form")).andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Lunch on Friday?"))
                .andExpect(jsonPath("$.sections[0].questions[0].required").value(true));

        JsonNode ideas = create(FAAS, fixture("survey-create-ideas"));
        assertThat(ideas.get("questions").get(0).get("type").asText()).isEqualTo("SHORT_TEXT");
        assertThat(ideas.get("questions").get(0).get("options")).isEmpty();

        JsonNode full = create(FAAS, fixture("survey-create-full"));
        assertThat(full.get("webhookUrl").asText()).isEqualTo("https://hooks.example.org/in");
        assertThat(full.get("webhookEvents")).hasSize(2);
        assertThat(full.get("requireLogin").asBoolean()).isTrue();
        assertThat(full.get("endDate").asText()).startsWith("2099-12-31");
        assertThat(full.get("questions").get(1).get("required").asBoolean()).isFalse();
        assertThat(full.get("questions").get(0).get("text").asText()).isEqualTo("How was it?"); // orderIndex order

        // type omitted: options make it a choice, no options a text question; required defaults to true
        JsonNode bare = create(FAAS, "{\"title\":\"Bare\",\"questions\":[{\"text\":\"Pick\",\"options\":[{\"text\":\"a\"},{\"text\":\"b\"}]},{\"text\":\"Say\"}]}");
        assertThat(bare.get("questions").get(0).get("type").asText()).isEqualTo("SINGLE_CHOICE");
        assertThat(bare.get("questions").get(1).get("type").asText()).isEqualTo("SHORT_TEXT");
        assertThat(bare.get("questions").get(0).get("required").asBoolean()).isTrue();
    }

    @Test
    void createdSurveyIsSingleSelectForRespondents() throws Exception {
        JsonNode c = create(FAAS, fixture("survey-create-lunch"));
        String token = c.get("shareToken").asText();
        long qid = c.get("questions").get(0).get("id").asLong();
        long yes = c.get("questions").get(0).get("options").get(0).get("id").asLong();
        long no = c.get("questions").get(0).get("options").get(1).get("id").asLong();
        mvc.perform(get("/r/" + token + "/form")).andExpect(jsonPath("$.sections[0].questions[0].type").value("SINGLE_CHOICE"));
        mvc.perform(TestData.submit(token, "{\"answers\":[{\"questionId\":" + qid + ",\"optionIds\":[" + yes + "," + no + "]}]}"))
                .andExpect(status().is4xxClientError());
        assertThat(jdbc.queryForObject("select count(*) from user_responses", Integer.class)).isZero();
        mvc.perform(TestData.submit(token, "{\"answers\":[{\"questionId\":" + qid + ",\"optionIds\":[" + yes + "]}]}"))
                .andExpect(status().isCreated());
    }

    @Test
    void compatNeedsTheSameRolesAndOwnsTheSurvey() throws Exception {
        String body = fixture("survey-create-lunch");
        create(FAAS, body);
        JsonNode mine = create(CREATOR, body);
        mvc.perform(post("/api/campaigns").with(NO_ROLE).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/campaigns").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is4xxClientError());
        long survey = mine.get("surveyId").asLong();
        assertThat(jdbc.queryForObject("select owner_sub from surveys where id = ?", String.class, survey)).isEqualTo("pau_creator");
        mvc.perform(get("/api/surveys/" + survey).with(OTHER)).andExpect(status().isNotFound());
        mvc.perform(get("/api/surveys/" + survey).with(CREATOR)).andExpect(status().isOk());
        mvc.perform(get("/api/surveys/" + survey).with(ADMIN)).andExpect(status().isOk());
        mvc.perform(get("/api/campaigns/" + mine.get("id").asLong()).with(OTHER)).andExpect(status().isNotFound());
    }

    private int rows() {
        return jdbc.queryForObject("select (select count(*) from surveys) + (select count(*) from survey_versions)"
                + " + (select count(*) from campaigns) + (select count(*) from questions)", Integer.class);
    }

    @Test
    void badLegacyBodiesAreAtomic() throws Exception {
        List<String> bad = List.of(
                "{\"title\":\"x\",\"questions\":[{\"text\":\"Pick\",\"type\":\"MULTIPLE_CHOICE\",\"options\":[]}]}", // choice without options
                "{\"title\":\"\",\"questions\":[{\"text\":\"Say\",\"type\":\"TEXT\"}]}", // empty title
                "{\"title\":\"x\",\"questions\":[{\"text\":\"\",\"type\":\"TEXT\"}]}", // empty question
                "{\"title\":\"x\",\"questions\":[{\"text\":\"Say\",\"type\":\"TEXT\"}],\"webhookUrl\":\"https://evil.example.com/x\"}"); // not allowlisted
        for (String b : bad) {
            mvc.perform(post("/api/campaigns").with(FAAS).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(b))
                    .andExpect(status().isBadRequest());
            assertThat(rows()).as(b).isZero();
        }
        mvc.perform(post("/api/campaigns").with(FAAS).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"x\",\"questions\":[]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/campaigns").with(FAAS).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"x\"}"))
                .andExpect(status().isBadRequest());
        assertThat(rows()).isZero();
    }

    @Test
    void surveyResultsMapping() throws Exception {
        String body = "{\"title\":\"Mixed\",\"questions\":["
                + "{\"text\":\"Pick\",\"type\":\"MULTIPLE_CHOICE\",\"required\":true,\"orderIndex\":1,\"options\":[{\"text\":\"Yes\",\"orderIndex\":1},{\"text\":\"No\",\"orderIndex\":2}]},"
                + "{\"text\":\"Say\",\"type\":\"TEXT\",\"required\":false,\"orderIndex\":2,\"options\":[]}]}";
        JsonNode c = create(FAAS, body);
        long id = c.get("id").asLong();
        String token = c.get("shareToken").asText();
        long pick = c.get("questions").get(0).get("id").asLong();
        long say = c.get("questions").get(1).get("id").asLong();
        long yes = c.get("questions").get(0).get("options").get(0).get("id").asLong();
        mvc.perform(TestData.submit(token, "{\"answers\":[{\"questionId\":" + pick + ",\"optionIds\":[" + yes + "]},{\"questionId\":" + say + ",\"text\":\"lovely\"}]}"))
                .andExpect(status().isCreated());

        // survey-results: GET /api/campaigns/{id} then /results, no query string
        JsonNode camp = json.readTree(mvc.perform(get("/api/campaigns/" + id).with(FAAS)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(camp.get("title").asText()).isEqualTo("Mixed");
        assertThat(camp.get("shareUrl").asText()).contains(token);
        assertThat(camp.get("acceptingResponses").asBoolean()).isTrue();
        JsonNode r = json.readTree(mvc.perform(get("/api/campaigns/" + id + "/results").with(FAAS)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(r.get("submissions").asLong()).isEqualTo(1);

        // what the function does with each question: q.type === "TEXT" ? textAnswers : options[].text/count
        JsonNode choice = r.get("questions").get(0);
        JsonNode text = r.get("questions").get(1);
        assertThat(choice.get("type").asText()).isNotEqualTo("TEXT");
        assertThat(choice.get("options").get(0).get("text").asText()).isEqualTo("Yes");
        assertThat(choice.get("options").get(0).get("count").asLong()).isEqualTo(1);
        assertThat(choice.get("options").get(1).get("count").asLong()).isZero();
        assertThat(text.get("type").asText()).isEqualTo("TEXT");
        assertThat(text.get("textAnswers")).extracting(JsonNode::asText).containsExactly("lovely");
        assertThat(text.get("questionType").asText()).isEqualTo("SHORT_TEXT"); // precise type is still available
        assertThat(choice.get("questionType").asText()).isEqualTo("SINGLE_CHOICE");
    }

    @Test
    void longTextAndDateQuestionsAreTextForLegacyReaders() throws Exception {
        String doc = "{\"title\":\"Types\",\"sections\":[{\"questions\":["
                + "{\"qid\":\"a\",\"type\":\"LONG_TEXT\",\"text\":\"Long\",\"required\":false},"
                + "{\"qid\":\"b\",\"type\":\"DATE\",\"text\":\"When\",\"required\":false},"
                + "{\"qid\":\"c\",\"type\":\"NPS\",\"text\":\"Recommend\",\"required\":false}]}]}";
        long survey = json.readTree(mvc.perform(post("/api/surveys").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"Types\"}")).andReturn().getResponse().getContentAsString()).get("id").asLong();
        mvc.perform(put("/api/surveys/" + survey + "/draft").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(doc)).andExpect(status().isOk());
        mvc.perform(post("/api/surveys/" + survey + "/publish").with(CREATOR).with(csrf())).andExpect(status().isOk());
        JsonNode c = json.readTree(mvc.perform(post("/api/campaigns").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"surveyId\":" + survey + "}")).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        JsonNode r = json.readTree(mvc.perform(get("/api/campaigns/" + c.get("id").asLong() + "/results").with(CREATOR))
                .andReturn().getResponse().getContentAsString());
        assertThat(r.get("questions").get(0).get("type").asText()).isEqualTo("TEXT");
        assertThat(r.get("questions").get(0).get("questionType").asText()).isEqualTo("LONG_TEXT");
        assertThat(r.get("questions").get(1).get("type").asText()).isEqualTo("TEXT");
        assertThat(r.get("questions").get(1).get("questionType").asText()).isEqualTo("DATE");
        assertThat(r.get("questions").get(2).get("type").asText()).isEqualTo("NPS");
    }

    @Test
    void otherFunctionsStillWork() throws Exception {
        long list = json.readTree(mvc.perform(post("/api/recipient-lists").with(FAAS).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"test-list\",\"members\":[\"a@example.com\",\"b@example.com\"]}")).andReturn().getResponse().getContentAsString())
                .get("id").asLong();
        // recipient-lists: GET /api/recipient-lists
        mvc.perform(get("/api/recipient-lists").with(FAAS)).andExpect(status().isOk()).andExpect(jsonPath("$[0].name").value("test-list"));
        JsonNode c = create(FAAS, fixture("survey-create-full").replace("\"requireLogin\":true", "\"requireLogin\":false"));
        long id = c.get("id").asLong();
        // survey-invite / survey-create's sendInvites: {to, listIds, note, from}
        mvc.perform(post("/api/campaigns/" + id + "/invites").with(FAAS).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"to\":[],\"listIds\":[" + list + "],\"note\":\"\",\"from\":\"Chris\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sent").value(2));
        assertThat(SMTP.messages()).hasSize(2);
        assertThat(SMTP.messages().get(0).data()).contains(c.get("shareToken").asText());
        // survey-webhook: PUT {url, events} removes the webhook with url "" and events null
        mvc.perform(put("/api/campaigns/" + id + "/webhook").with(FAAS).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"url\":\"\",\"events\":null}")).andExpect(status().isOk());
        mvc.perform(get("/api/campaigns/" + id).with(FAAS)).andExpect(jsonPath("$.webhookUrl").doesNotExist());
        // deploy.sh: an unauthenticated GET /api/campaigns is refused (401)
        mvc.perform(get("/api/campaigns")).andExpect(status().isUnauthorized());
    }
}
