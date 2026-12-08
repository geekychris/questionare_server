package com.example.questionnaire.survey;

import com.example.questionnaire.support.ApiHelper;
import com.example.questionnaire.support.TestData;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The builder API: create (blank and from templates), edit the draft as a document, validation, ownership. */
@SpringBootTest
@AutoConfigureMockMvc
class SurveyApiTest {

    static final String TOKEN = "survey-token-0123456789abcdefgh";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("app.api-tokens", () -> "builder=" + TOKEN);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;

    static RequestPostProcessor user(String sub, String name, String... roles) {
        List<GrantedAuthority> a = Arrays.stream(roles).map(r -> (GrantedAuthority) new SimpleGrantedAuthority("ROLE_" + r.toUpperCase())).toList();
        return oidcLogin().authorities(a).idToken(t -> t.subject(sub).claim("preferred_username", name).claim("roles", List.of(roles)));
    }

    static final RequestPostProcessor ADMIN = user("pau_admin", "chris", "admin");
    static final RequestPostProcessor CREATOR = user("pau_creator", "carol", "creator");
    static final RequestPostProcessor OTHER = user("pau_creator2", "dave", "creator");
    static final RequestPostProcessor BEARER = req -> {
        req.addHeader("Authorization", "Bearer " + TOKEN);
        return req;
    };

    @BeforeEach
    void clean() {
        TestData.clean(jdbc);
    }

    JsonNode body(MvcResult r) throws Exception {
        return json.readTree(r.getResponse().getContentAsString());
    }

    JsonNode create(RequestPostProcessor who, String body) throws Exception {
        return body(mvc.perform(post("/api/surveys").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn());
    }

    MvcResult putDraft(RequestPostProcessor who, long id, JsonNode doc, int expect) throws Exception {
        return mvc.perform(put("/api/surveys/" + id + "/draft").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(doc))).andExpect(status().is(expect)).andReturn();
    }

    /** The survey's draft with its questions replaced by {@code questionsJson}. */
    JsonNode withQuestions(JsonNode doc, String questionsJson) throws Exception {
        var copy = (com.fasterxml.jackson.databind.node.ObjectNode) doc.deepCopy();
        var section = json.createObjectNode();
        section.putNull("title");
        section.set("questions", json.readTree(questionsJson));
        copy.set("sections", json.createArrayNode().add(section));
        return copy;
    }

    String errorPaths(MvcResult r) throws Exception {
        StringBuilder b = new StringBuilder();
        body(r).get("errors").forEach(e -> b.append(e.get("path").asText()).append(" | ").append(e.get("message").asText()).append('\n'));
        return b.toString();
    }

    @Test
    void createBlankSurveyIsAValidDraft() throws Exception {
        JsonNode s = create(CREATOR, "{\"title\":\"My survey\"}");
        assertThat(s.get("status").asText()).isEqualTo("DRAFT");
        assertThat(s.get("versionNo").asInt()).isEqualTo(1);
        assertThat(s.get("editable").asBoolean()).isTrue();
        assertThat(s.get("key").asText()).isEqualTo("my_survey");
        assertThat(s.get("sections")).hasSize(1);
        mvc.perform(post("/api/surveys").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void everyTemplateCreatesAValidDraftThatPublishes() throws Exception {
        mvc.perform(get("/api/surveys/templates").with(CREATOR)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$[0].name").value("event_feedback"));
        for (String t : new String[]{"event_feedback", "product_feedback", "nps", "conference_session_feedback"}) {
            JsonNode s = create(CREATOR, "{\"template\":\"" + t + "\"}");
            assertThat(s.get("status").asText()).isEqualTo("DRAFT");
            assertThat(s.get("title").asText()).isNotBlank();
            Set<String> qids = new HashSet<>();
            Set<String> names = new HashSet<>();
            for (JsonNode sec : s.get("sections")) {
                for (JsonNode q : sec.get("questions")) {
                    assertThat(qids.add(q.get("qid").asText())).isTrue();
                    assertThat(names.add(q.get("machineName").asText())).isTrue();
                    assertThat(q.get("qid").asText()).hasSize(36); // fresh uuids, not the template's keys
                }
            }
            assertThat(qids).isNotEmpty();
            mvc.perform(post("/api/surveys/" + s.get("id").asLong() + "/publish").with(CREATOR).with(csrf())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("PUBLISHED"));
        }
        mvc.perform(post("/api/surveys").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"template\":\"nope\"}"))
                .andExpect(status().isBadRequest());
        // the templates use the nine types between them and show-if rules survive the qid remap
        JsonNode ev = create(CREATOR, "{\"template\":\"event_feedback\"}");
        JsonNode why = ev.get("sections").get(0).get("questions").get(2);
        assertThat(why.get("showIf").get("qid").asText()).isEqualTo(ev.get("sections").get(0).get("questions").get(1).get("qid").asText());
    }

    @Test
    void putDraftStoresOrderSectionsRequiredFlagsAndOptions() throws Exception {
        JsonNode s = create(CREATOR, "{\"title\":\"Full\"}");
        long id = s.get("id").asLong();
        String qs1 = """
                [{"qid":"a","type":"SINGLE_CHOICE","text":"Pick one","required":true,"options":[{"text":"Red"},{"text":"Blue"}]},
                 {"qid":"b","type":"RATING","text":"Rate it","required":false,"config":{"max":10}},
                 {"qid":"c","type":"YES_NO","text":"Sure?","required":true,"showIf":{"qid":"a","op":"eq","value":"red"}}]""";
        var doc = (com.fasterxml.jackson.databind.node.ObjectNode) withQuestions(s, qs1);
        doc.put("title", "Full survey");
        doc.put("intro", "Hello");
        var second = json.createObjectNode().put("title", "Page two");
        second.set("questions", json.readTree("[{\"qid\":\"d\",\"type\":\"DATE\",\"text\":\"When?\"}]"));
        ((com.fasterxml.jackson.databind.node.ArrayNode) doc.get("sections")).add(second);
        ((com.fasterxml.jackson.databind.node.ObjectNode) doc.get("sections").get(0)).put("title", "Page one");

        JsonNode saved = body(putDraft(CREATOR, id, doc, 200));
        assertThat(saved.get("title").asText()).isEqualTo("Full survey");
        assertThat(saved.get("intro").asText()).isEqualTo("Hello");
        assertThat(saved.get("sections")).hasSize(2);
        assertThat(saved.get("sections").get(0).get("title").asText()).isEqualTo("Page one");
        JsonNode q = saved.get("sections").get(0).get("questions");
        assertThat(q).hasSize(3);
        assertThat(q.get(0).get("required").asBoolean()).isTrue();
        assertThat(q.get(1).get("required").asBoolean()).isFalse();
        assertThat(q.get(0).get("options").get(1).get("text").asText()).isEqualTo("Blue");
        assertThat(q.get(0).get("options").get(1).get("value").asText()).isEqualTo("blue");
        assertThat(q.get(1).get("config").get("max").asInt()).isEqualTo(10);
        assertThat(q.get(2).get("showIf").get("op").asText()).isEqualTo("eq");
        assertThat(saved.get("sections").get(1).get("questions").get(0).get("machineName").asText()).isEqualTo("when");
        assertThat(q.get(0).get("machineName").asText()).isEqualTo("pick_one");

        // reading it back gives the same document
        assertThat(body(mvc.perform(get("/api/surveys/" + id).with(CREATOR)).andExpect(status().isOk()).andReturn())).isEqualTo(saved);
    }

    @Test
    void reorderingChangesOrderButKeepsQidsAndMachineNames() throws Exception {
        long id = create(CREATOR, "{\"title\":\"Order\"}").get("id").asLong();
        JsonNode base = body(mvc.perform(get("/api/surveys/" + id).with(CREATOR)).andReturn());
        String qs = "[{\"qid\":\"a\",\"type\":\"SHORT_TEXT\",\"text\":\"First one\"},{\"qid\":\"b\",\"type\":\"SHORT_TEXT\",\"text\":\"Second one\"},{\"qid\":\"c\",\"type\":\"SHORT_TEXT\",\"text\":\"Third one\"}]";
        JsonNode first = body(putDraft(CREATOR, id, withQuestions(base, qs), 200));
        var qsNode = first.get("sections").get(0).get("questions");
        var reordered = json.createArrayNode().add(qsNode.get(2)).add(qsNode.get(0)).add(qsNode.get(1));
        JsonNode second = body(putDraft(CREATOR, id, withQuestions(first, json.writeValueAsString(reordered)), 200));
        var out = second.get("sections").get(0).get("questions");
        assertThat(List.of(out.get(0).get("qid").asText(), out.get(1).get("qid").asText(), out.get(2).get("qid").asText())).containsExactly("c", "a", "b");
        assertThat(List.of(out.get(0).get("machineName").asText(), out.get(1).get("machineName").asText(), out.get(2).get("machineName").asText()))
                .containsExactly("third_one", "first_one", "second_one");
        assertThat(jdbc.queryForList("select qid from questions order by order_index", String.class)).containsExactly("c", "a", "b");
        // an edit of the wording leaves the name alone
        var edited = (com.fasterxml.jackson.databind.node.ObjectNode) out.get(1).deepCopy();
        edited.put("text", "Something else entirely");
        edited.putNull("machineName");
        JsonNode third = body(putDraft(CREATOR, id, withQuestions(second, json.writeValueAsString(json.createArrayNode().add(out.get(0)).add(edited).add(out.get(2)))), 200));
        assertThat(third.get("sections").get(0).get("questions").get(1).get("machineName").asText()).isEqualTo("first_one");
    }

    @Test
    void validationErrorsAre400WithPaths() throws Exception {
        long id = create(CREATOR, "{\"title\":\"V\"}").get("id").asLong();
        JsonNode base = body(mvc.perform(get("/api/surveys/" + id).with(CREATOR)).andReturn());

        var noTitle = (com.fasterxml.jackson.databind.node.ObjectNode) base.deepCopy();
        noTitle.put("title", " ");
        assertThat(errorPaths(putDraft(CREATOR, id, noTitle, 400))).contains("title");

        assertThat(errorPaths(putDraft(CREATOR, id, withQuestions(base,
                "[{\"qid\":\"a\",\"type\":\"SINGLE_CHOICE\",\"text\":\"Pick\",\"options\":[{\"text\":\"Only one\"}]}]"), 400)))
                .contains("sections[0].questions[0].options").contains("at least 2 options");
        assertThat(errorPaths(putDraft(CREATOR, id, withQuestions(base,
                "[{\"qid\":\"a\",\"type\":\"RATING\",\"text\":\"Rate\",\"config\":{\"max\":7}}]"), 400))).contains("rating max must be 5 or 10");
        assertThat(errorPaths(putDraft(CREATOR, id, withQuestions(base,
                "[{\"qid\":\"a\",\"type\":\"SHORT_TEXT\",\"text\":\"A\",\"showIf\":{\"qid\":\"b\",\"op\":\"answered\"}},{\"qid\":\"b\",\"type\":\"SHORT_TEXT\",\"text\":\"B\"}]"), 400)))
                .contains("sections[0].questions[0].showIf").contains("earlier question");
        assertThat(errorPaths(putDraft(CREATOR, id, withQuestions(base,
                "[{\"qid\":\"a\",\"type\":\"POEM\",\"text\":\"A\"}]"), 400))).contains("unknown question type POEM");
        assertThat(errorPaths(putDraft(CREATOR, id, withQuestions(base,
                "[{\"qid\":\"a\",\"machineName\":\"same\",\"type\":\"SHORT_TEXT\",\"text\":\"A\"},{\"qid\":\"b\",\"machineName\":\"same\",\"type\":\"SHORT_TEXT\",\"text\":\"B\"}]"), 400)))
                .contains("duplicate machine name same");
        assertThat(errorPaths(putDraft(CREATOR, id, withQuestions(base,
                "[{\"qid\":\"a\",\"machineName\":\"Bad Name\",\"type\":\"SHORT_TEXT\",\"text\":\"A\"}]"), 400))).contains("snake_case");
        assertThat(errorPaths(putDraft(CREATOR, id, withQuestions(base,
                "[{\"qid\":\"a\",\"type\":\"OTHER\",\"text\":\"A\",\"options\":[{\"text\":\"x\"},{\"text\":\"y\"}]}]"), 400))).contains("allowOther");
        assertThat(errorPaths(putDraft(CREATOR, id, withQuestions(base,
                "[{\"qid\":\"a\",\"type\":\"SHORT_TEXT\",\"text\":\"\"}]"), 400))).contains("question text is required");
        // nothing was stored by the failed saves
        assertThat(jdbc.queryForObject("select count(*) from questions", Integer.class)).isZero();
        // a draft with no questions can't be published
        mvc.perform(post("/api/surveys/" + id + "/publish").with(CREATOR).with(csrf())).andExpect(status().isBadRequest());
    }

    @Test
    void onlyTheOwnerOrAnAdminOrAnApiTokenCanUseASurvey() throws Exception {
        long mine = create(CREATOR, "{\"title\":\"Mine\"}").get("id").asLong();
        mvc.perform(get("/api/surveys/" + mine).with(OTHER)).andExpect(status().isNotFound());
        mvc.perform(put("/api/surveys/" + mine + "/draft").with(OTHER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"x\",\"sections\":[]}")).andExpect(status().isNotFound());
        mvc.perform(post("/api/surveys/" + mine + "/publish").with(OTHER).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(post("/api/surveys/" + mine + "/duplicate").with(OTHER).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(get("/api/surveys").with(OTHER)).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/surveys").with(CREATOR)).andExpect(jsonPath("$.length()").value(1));
        // admin sees and edits it
        mvc.perform(get("/api/surveys").with(ADMIN)).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get("/api/surveys/" + mine).with(ADMIN)).andExpect(status().isOk());
        // an api token is a creator named api:<label>: own surveys only
        long viaToken = create(BEARER, "{\"title\":\"By token\"}").get("id").asLong();
        mvc.perform(get("/api/surveys/" + viaToken).with(BEARER)).andExpect(status().isOk());
        mvc.perform(get("/api/surveys/" + mine).with(BEARER)).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("select owner_sub from surveys where id = ?", String.class, viaToken)).isEqualTo("api:builder");
        // unauthenticated → 401, respondent role → 403
        mvc.perform(get("/api/surveys")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/surveys").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"x\"}")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/surveys").with(user("pau_r", "rita", "respondent"))).andExpect(status().isForbidden());
        // delete a survey nobody uses
        mvc.perform(delete("/api/surveys/" + viaToken).with(BEARER).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get("/api/surveys/" + viaToken).with(BEARER)).andExpect(status().isNotFound());
    }

    @Test
    void listShowsStatusAndVersion() throws Exception {
        long id = new ApiHelper(mvc, json).publishedSurvey(CREATOR, ApiHelper.LUNCH);
        mvc.perform(get("/api/surveys").with(CREATOR)).andExpect(jsonPath("$[0].id").value(id))
                .andExpect(jsonPath("$[0].status").value("PUBLISHED"))
                .andExpect(jsonPath("$[0].latestVersion").value(1))
                .andExpect(jsonPath("$[0].publishedVersion").value(1))
                .andExpect(jsonPath("$[0].campaigns").value(0));
    }
}
