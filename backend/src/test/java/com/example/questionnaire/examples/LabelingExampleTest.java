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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The labeling example in docs/examples/labeling works as documented: import the survey, replay the
 * example responses through the public respondent API, export, and get the checked-in LabelHive tasks.
 * Run with {@code -Dexample.update=true} to rewrite labelhive-tasks.jsonl after changing the dataset.
 */
@SpringBootTest
@AutoConfigureMockMvc
class LabelingExampleTest {

    static final Path DIR = Path.of("..", "docs", "examples", "labeling");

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

    List<JsonNode> lines(Path file) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String l : Files.readAllLines(file, StandardCharsets.UTF_8)) if (!l.isBlank()) out.add(json.readTree(l));
        return out;
    }

    /** Answers for one dataset row, keyed by machine name (= qid in this survey), as POST /r/{token}/responses takes them. */
    String answers(JsonNode form, JsonNode row) {
        ArrayNode out = json.createArrayNode();
        for (JsonNode q : form.get("sections").get(0).get("questions")) addAnswer(out, q, row);
        for (JsonNode q : form.get("sections").get(1).get("questions")) addAnswer(out, q, row);
        ObjectNode body = json.createObjectNode();
        body.set("answers", out);
        return body.toString();
    }

    void addAnswer(ArrayNode out, JsonNode q, JsonNode row) {
        JsonNode v = row.get(q.get("qid").asText());
        if (v == null) return;
        ObjectNode a = json.createObjectNode().put("questionId", q.get("id").asLong());
        switch (q.get("type").asText()) {
            case "SINGLE_CHOICE" -> {
                for (JsonNode o : q.get("options")) if (o.get("text").asText().equalsIgnoreCase(v.asText())) a.put("optionId", o.get("id").asLong());
            }
            case "RATING", "NPS" -> a.put("value", v.asText());
            case "YES_NO" -> a.put("value", v.asText());
            default -> a.put("text", v.asText());
        }
        out.add(a);
    }

    @Test
    void replayingTheExampleGivesTheCheckedInLabelHiveTasks() throws Exception {
        ApiHelper api = new ApiHelper(mvc, json);
        RequestPostProcessor who = creator();
        long survey = api.publishedSurvey(who, Files.readString(DIR.resolve("survey.json")));
        JsonNode campaign = api.campaign(who, survey, "\"name\":\"Labeling example\"");
        String token = campaign.get("shareToken").asText();
        JsonNode form = api.form(token);

        List<JsonNode> rows = lines(DIR.resolve("responses.jsonl"));
        assertThat(rows.size()).as("the example has at least 50 responses").isGreaterThanOrEqualTo(50);
        for (JsonNode row : rows) {
            mvc.perform(TestData.submit(token, answers(form, row))).andExpect(status().isCreated());
        }

        long id = campaign.get("id").asLong();
        String tasks = mvc.perform(get("/api/campaigns/" + id + "/export?format=labelhive").with(who))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        List<JsonNode> exported = new ArrayList<>();
        for (String l : tasks.split("\n")) if (!l.isBlank()) exported.add(json.readTree(l));

        // one task per free-text answer, and nothing but the free text
        Set<String> expectedTexts = new LinkedHashSet<>();
        int expected = 0;
        for (JsonNode row : rows) {
            for (String f : List.of("likes", "problems")) {
                if (row.has(f)) { expected++; expectedTexts.add(f + "|" + row.get(f).asText()); }
            }
        }
        assertThat(exported).hasSize(expected);
        Set<String> got = new LinkedHashSet<>();
        for (JsonNode t : exported) got.add(t.get("data").get("field").asText() + "|" + t.get("data").get("text").asText());
        assertThat(got).isEqualTo(expectedTexts);

        // the checked-in file is the same export, minus ids that change on every run
        List<String> normalised = new ArrayList<>();
        for (JsonNode t : exported) normalised.add(stable(t, normalised.size() + 1));
        Path file = DIR.resolve("labelhive-tasks.jsonl");
        if (Boolean.getBoolean("example.update")) {
            Files.write(file, (String.join("\n", normalised) + "\n").getBytes(StandardCharsets.UTF_8));
        }
        List<String> checkedIn = new ArrayList<>();
        for (JsonNode t : lines(file)) checkedIn.add(t.toString());
        assertThat(checkedIn).containsExactlyInAnyOrderElementsOf(normalised);

        // the gold labels cover the three sentiment classes the labeling README asks for
        Set<String> classes = new LinkedHashSet<>();
        for (String l : Files.readAllLines(DIR.resolve("gold-labels.csv")).subList(1, Files.readAllLines(DIR.resolve("gold-labels.csv")).size())) {
            classes.add(l.split(",")[2]);
        }
        assertThat(classes).contains("positive", "neutral", "negative");

        // and the warehouse view agrees on the row count
        String csv = mvc.perform(get("/api/campaigns/" + id + "/export?format=csv").with(who))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv.trim().split("\r?\n")).hasSize(rows.size() + 1);
        assertThat(csv).startsWith("submission_id");
    }

    /** Replaces everything that differs between runs (database ids, tokens, times) with fixed values. */
    String stable(JsonNode task, int n) {
        ObjectNode t = task.deepCopy();
        ObjectNode data = (ObjectNode) t.get("data");
        t.put("id", String.format("task-%03d", n));
        data.put("campaign", 1);
        data.put("submission_id", "example");
        ObjectNode meta = (ObjectNode) t.get("metadata");
        meta.put("survey_id", 1);
        meta.put("submitted_at", "2026-01-01T00:00:00Z");
        return t.toString();
    }
}
