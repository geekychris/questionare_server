package com.example.questionnaire.examples;

import com.example.questionnaire.support.ApiHelper;
import com.example.questionnaire.support.TestData;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * examples/event-feedback (SURVEY-6) without Docker: the built-in template is the example's survey, the checked-in
 * dataset is well formed, and replaying it through the personal no-account links gives the counts the loader asserts.
 * The compose stack (warehouse, LabelHive) is covered by the CI job "example".
 */
@SpringBootTest
@AutoConfigureMockMvc
class EventFeedbackExampleTest {

    static final Path DIR = Path.of("..", "examples", "event-feedback");
    static final Set<String> SENTIMENTS = Set.of("positive", "negative", "mixed", "off_topic");
    static final Set<String> TOPICS = Set.of("keynotes", "workshops", "networking", "venue", "food", "schedule", "speakers", "tools_demos");
    static final List<String> FREE_TEXT = List.of("liked", "improve");

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        TestData.clean(jdbc);
    }

    static RequestPostProcessor creator() {
        return SecurityMockMvcRequestPostProcessors.oidcLogin()
                .authorities(new SimpleGrantedAuthority("ROLE_CREATOR"))
                .idToken(t -> t.subject("pau_example").claim("preferred_username", "example"));
    }

    List<JsonNode> responses() throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String l : Files.readAllLines(DIR.resolve("responses.jsonl"), StandardCharsets.UTF_8)) if (!l.isBlank()) out.add(json.readTree(l));
        return out;
    }

    /** Parses the example's CSV files (quoted cells, no embedded line breaks). */
    static List<List<String>> csv(Path file) throws Exception {
        List<List<String>> rows = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            List<String> cells = new ArrayList<>();
            StringBuilder cur = new StringBuilder();
            boolean quoted = false;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (quoted) {
                    if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') { cur.append('"'); i++; }
                    else if (c == '"') quoted = false;
                    else cur.append(c);
                } else if (c == '"') quoted = true;
                else if (c == ',') { cells.add(cur.toString()); cur.setLength(0); }
                else cur.append(c);
            }
            cells.add(cur.toString());
            rows.add(cells);
        }
        return rows;
    }

    @Test
    void templateMatchesExample() throws Exception {
        JsonNode list = json.readTree(mvc.perform(get("/api/surveys/templates").with(creator())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        JsonNode info = null;
        for (JsonNode t : list) if (t.get("name").asText().equals("conference_session_feedback")) info = t;
        assertThat(info).as("the template is listed").isNotNull();
        assertThat(info.get("title").asText()).isEqualTo("Conference session feedback");
        assertThat(info.get("questions").asInt()).isEqualTo(6);

        JsonNode example = json.readTree(Files.readString(DIR.resolve("survey.json")));
        JsonNode builtIn = json.readTree(Path.of("src", "main", "resources", "templates", "conference_session_feedback.json").toFile());
        assertThat(example).as("examples/event-feedback/survey.json is the built-in template").isEqualTo(builtIn);

        List<String> names = new ArrayList<>(), types = new ArrayList<>();
        for (JsonNode s : example.get("sections")) for (JsonNode q : s.get("questions")) {
            names.add(q.get("machineName").asText());
            types.add(q.get("type").asText());
        }
        assertThat(names).containsExactly("session", "rating", "nps", "liked", "improve", "topics");
        assertThat(types).containsExactly("SINGLE_CHOICE", "RATING", "NPS", "LONG_TEXT", "LONG_TEXT", "MULTIPLE_CHOICE");

        // it creates a valid draft that publishes, like every template
        JsonNode created = json.readTree(mvc.perform(post("/api/surveys").with(creator()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"template\":\"conference_session_feedback\"}")).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString());
        mvc.perform(post("/api/surveys/" + created.get("id").asLong() + "/publish").with(creator()).with(csrf())).andExpect(status().isOk());
    }

    @Test
    void datasetShape() throws Exception {
        JsonNode survey = json.readTree(Files.readString(DIR.resolve("survey.json")));
        JsonNode topicsQ = null, sessionQ = null;
        for (JsonNode s : survey.get("sections")) for (JsonNode q : s.get("questions")) {
            if (q.get("machineName").asText().equals("topics")) topicsQ = q;
            if (q.get("machineName").asText().equals("session")) sessionQ = q;
        }
        Set<String> topicTexts = new HashSet<>(), sessionTexts = new HashSet<>();
        for (JsonNode o : topicsQ.get("options")) topicTexts.add(o.get("text").asText());
        for (JsonNode o : sessionQ.get("options")) sessionTexts.add(o.get("text").asText());

        List<List<String>> people = csv(DIR.resolve("recipients.csv"));
        assertThat(people.get(0)).containsExactly("name", "email", "segment", "role");
        assertThat(people).hasSize(201);
        Set<String> emails = new HashSet<>();
        for (List<String> p : people.subList(1, people.size())) {
            assertThat(p.get(1)).endsWith("@example.com");
            emails.add(p.get(1));
        }
        assertThat(emails).hasSize(200);

        List<JsonNode> rows = responses();
        assertThat(rows).hasSize(200);
        Set<String> sentiments = new HashSet<>(), topics = new HashSet<>();
        for (int i = 0; i < rows.size(); i++) {
            JsonNode r = rows.get(i);
            assertThat(r.get("row").asInt()).isEqualTo(i);
            assertThat(sessionTexts).contains(r.get("session").asText());
            assertThat(r.get("rating").asInt()).isBetween(1, 5);
            assertThat(r.get("nps").asInt()).isBetween(0, 10);
            for (JsonNode t : r.get("topics")) assertThat(topicTexts).contains(t.asText());
            for (String f : FREE_TEXT) {
                assertThat(r.get(f).asText()).as("row %d %s", i, f).isNotBlank();
                JsonNode truth = r.get("_truth").get(f);
                assertThat(SENTIMENTS).contains(truth.get("sentiment").asText());
                sentiments.add(truth.get("sentiment").asText());
                for (JsonNode t : truth.get("topics")) { assertThat(TOPICS).contains(t.asText()); topics.add(t.asText()); }
            }
        }
        assertThat(sentiments).as("all four sentiment classes appear").isEqualTo(SENTIMENTS);
        assertThat(topics).as("every topic is mentioned somewhere").isEqualTo(TOPICS);

        List<List<String>> gold = csv(DIR.resolve("gold.csv"));
        assertThat(gold.get(0)).containsExactly("row", "field", "text", "sentiment", "topics");
        assertThat(gold).hasSize(41);
        Set<String> goldSentiments = new HashSet<>(), goldKeys = new HashSet<>();
        for (List<String> g : gold.subList(1, gold.size())) {
            JsonNode r = rows.get(Integer.parseInt(g.get(0)));
            assertThat(FREE_TEXT).contains(g.get(1));
            assertThat(r.get(g.get(1)).asText()).as("gold text is the response text").isEqualTo(g.get(2));
            assertThat(SENTIMENTS).contains(g.get(3));
            assertThat(g.get(3)).as("gold agrees with the dataset truth").isEqualTo(r.get("_truth").get(g.get(1)).get("sentiment").asText());
            for (String t : g.get(4).split("\\|")) assertThat(Set.copyOf(TOPICS)).contains(t.equals("none") ? "keynotes" : t);
            goldSentiments.add(g.get(3));
            assertThat(goldKeys.add(g.get(0) + ":" + g.get(1))).isTrue();
        }
        assertThat(goldSentiments).isEqualTo(SENTIMENTS);
    }

    @Test
    void replayThroughPersonalLinks() throws Exception {
        ApiHelper api = new ApiHelper(mvc, json);
        RequestPostProcessor who = creator();
        long survey = api.publishedSurvey(who, Files.readString(DIR.resolve("survey.json")));
        JsonNode campaign = api.campaignAsPosted(who, survey, "\"name\":\"Conference 2026 feedback\",\"carryAttributes\":true");
        long id = campaign.get("id").asLong();

        JsonNode imported = json.readTree(mvc.perform(post("/api/recipient-lists/import").param("name", "Conference attendees").with(who).with(csrf())
                        .contentType("text/csv").content(Files.readString(DIR.resolve("recipients.csv"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(imported.get("imported").asInt()).isEqualTo(200);
        mvc.perform(post("/api/campaigns/" + id + "/recipients/sync").with(who).with(csrf()).contentType("application/json")
                .content("{\"listIds\":[" + imported.get("list").get("id").asLong() + "]}")).andExpect(status().isOk());
        String links = mvc.perform(post("/api/campaigns/" + id + "/links").with(who).with(csrf())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String[] lines = links.trim().split("\r?\n");
        assertThat(lines).hasSize(201);

        List<JsonNode> rows = responses();
        List<List<String>> people = csv(DIR.resolve("recipients.csv"));
        String firstToken = null, firstBody = null;
        for (int i = 0; i < rows.size(); i++) {
            List<String> cells = csv(lines[i + 1]);
            assertThat(cells.get(1)).isEqualTo(people.get(i + 1).get(1));
            String token = cells.get(2).substring(cells.get(2).lastIndexOf('/') + 1);
            JsonNode form = json.readTree(mvc.perform(get("/r/k/" + token + "/form")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            String body = answers(form, rows.get(i));
            // no credentials: a respondent has no account
            mvc.perform(post("/r/k/" + token + "/responses").header("X-Respondent", "1").contentType("application/json").content(body))
                    .andExpect(status().isCreated());
            if (i == 0) { firstToken = token; firstBody = body; }
        }

        // wide export: 200 rows, attributes carried as columns
        String wide = mvc.perform(get("/api/campaigns/" + id + "/export?format=csv&limit=1000").with(who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String[] wideLines = wide.trim().split("\r?\n");
        assertThat(wideLines).hasSize(201);
        assertThat(wideLines[0]).contains("attr_segment").contains("attr_role").doesNotContain("email");
        assertThat(wide).doesNotContain("@example.com");

        // labelhive export: one task per free-text answer
        String tasks = mvc.perform(get("/api/campaigns/" + id + "/export?format=labelhive&limit=1000").with(who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        Set<String> units = new HashSet<>();
        int n = 0;
        for (String l : tasks.split("\n")) {
            if (l.isBlank()) continue;
            JsonNode t = json.readTree(l);
            n++;
            assertThat(FREE_TEXT).contains(t.get("data").get("field").asText());
            assertThat(t.get("data").get("attributes").get("segment").asText()).isIn("attendee", "speaker", "sponsor", "student");
            units.add(t.get("data").get("submission_id").asText() + ":" + t.get("data").get("field").asText());
        }
        assertThat(n).isEqualTo(400);
        assertThat(units).hasSize(400);

        // a second submit through the same link adds nothing
        int before = jdbc.queryForObject("select count(*) from user_responses", Integer.class);
        assertThat(jdbc.queryForObject("select count(distinct submission_id) from user_responses", Integer.class)).isEqualTo(200);
        mvc.perform(post("/r/k/" + firstToken + "/responses").header("X-Respondent", "1").contentType("application/json").content(firstBody));
        assertThat(jdbc.queryForObject("select count(*) from user_responses", Integer.class)).isEqualTo(before);
        assertThat(jdbc.queryForObject("select count(distinct submission_id) from user_responses", Integer.class)).isEqualTo(200);
    }

    static List<String> csv(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') { cur.append('"'); i++; }
                else if (c == '"') quoted = false;
                else cur.append(c);
            } else if (c == '"') quoted = true;
            else if (c == ',') { cells.add(cur.toString()); cur.setLength(0); }
            else cur.append(c);
        }
        cells.add(cur.toString());
        return cells;
    }

    /** One dataset row as the body of POST /r/k/{token}/responses, matching questions by qid (= machine name here). */
    String answers(JsonNode form, JsonNode row) {
        ArrayNode out = json.createArrayNode();
        for (JsonNode s : form.get("sections")) for (JsonNode q : s.get("questions")) {
            JsonNode v = row.get(q.get("qid").asText());
            if (v == null) continue;
            ObjectNode a = json.createObjectNode().put("questionId", q.get("id").asLong());
            switch (q.get("type").asText()) {
                case "SINGLE_CHOICE" -> {
                    for (JsonNode o : q.get("options")) if (o.get("text").asText().equals(v.asText())) a.put("optionId", o.get("id").asLong());
                }
                case "MULTIPLE_CHOICE" -> {
                    ArrayNode ids = a.putArray("optionIds");
                    for (JsonNode o : q.get("options")) for (JsonNode t : v) if (o.get("text").asText().equals(t.asText())) ids.add(o.get("id").asLong());
                }
                case "RATING", "NPS" -> a.put("value", v.asText());
                default -> a.put("text", v.asText());
            }
            out.add(a);
        }
        ObjectNode body = json.createObjectNode();
        body.set("answers", out);
        return body.toString();
    }
}
