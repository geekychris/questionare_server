package com.example.questionnaire.examples;

import com.example.questionnaire.support.ApiHelper;
import com.example.questionnaire.support.TestData;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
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
class LabelingExampleTest extends com.example.questionnaire.labelhive.LabelingFlowBase {

    static final Path DIR = Path.of("..", "docs", "examples", "labeling");

    @Autowired
    com.example.questionnaire.events.Pseudonymizer pseudonyms;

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

    /**
     * The same dataset sent as a campaign to a recipient list (docs/examples/labeling/recipients.csv): import the list,
     * download the personal links, answer through them, and the LabelHive tasks carry data.attributes
     * (segment, role) but never the email or the name.
     */
    @Test
    void replayingThroughPersonalLinksCarriesTheRecipientAttributesIntoTheTasks() throws Exception {
        ApiHelper api = new ApiHelper(mvc, json);
        RequestPostProcessor who = creator();
        long survey = api.publishedSurvey(who, Files.readString(DIR.resolve("survey.json")));
        JsonNode campaign = api.campaign(who, survey, "\"name\":\"Labeling example (personal links)\",\"carryAttributes\":true");
        long id = campaign.get("id").asLong();

        String recipients = Files.readString(DIR.resolve("recipients.csv"));
        JsonNode imported = json.readTree(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/recipient-lists/import")
                        .param("name", "Example people").with(who).with(SecurityMockMvcRequestPostProcessors.csrf()).contentType("text/csv").content(recipients))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(imported.get("imported").asInt()).isEqualTo(60);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/campaigns/" + id + "/recipients/sync").with(who)
                        .with(SecurityMockMvcRequestPostProcessors.csrf()).contentType("application/json")
                        .content("{\"listIds\":[" + imported.get("list").get("id").asLong() + "]}")).andExpect(status().isOk());
        String links = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/campaigns/" + id + "/links").with(who)
                        .with(SecurityMockMvcRequestPostProcessors.csrf())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        List<JsonNode> rows = lines(DIR.resolve("responses.jsonl"));
        String[] linkLines = links.trim().split("\r?\n");
        assertThat(linkLines).hasSize(61);
        for (int i = 0; i < rows.size(); i++) {
            String[] cells = linkLines[i + 1].split(",");
            assertThat(cells[1]).isEqualTo(String.format("person%02d@example.test", i));
            String token = cells[2].substring(cells[2].lastIndexOf('/') + 1);
            JsonNode form = json.readTree(mvc.perform(get("/r/k/" + token + "/form")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/r/k/" + token + "/responses").header("X-Respondent", "1")
                    .contentType("application/json").content(answers(form, rows.get(i)))).andExpect(status().isCreated());
        }

        String tasks = mvc.perform(get("/api/campaigns/" + id + "/export?format=labelhive").with(who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(tasks).doesNotContain("example.test").doesNotContain("Person ");
        List<String> normalised = new ArrayList<>();
        for (String l : tasks.split("\n")) {
            if (l.isBlank()) continue;
            JsonNode t = json.readTree(l);
            assertThat(t.get("data").get("attributes").get("segment").asText()).isIn("free", "team", "enterprise");
            assertThat(t.get("data").get("attributes").get("role").asText()).isIn("admin", "member", "viewer");
            normalised.add(stable(t, normalised.size() + 1));
        }
        Path file = DIR.resolve("labelhive-tasks-with-attributes.jsonl");
        if (Boolean.getBoolean("example.update")) {
            Files.write(file, (String.join("\n", normalised) + "\n").getBytes(StandardCharsets.UTF_8));
        }
        List<String> checkedIn = new ArrayList<>();
        for (JsonNode t : lines(file)) checkedIn.add(t.toString());
        assertThat(checkedIn).containsExactlyInAnyOrderElementsOf(normalised);

        // the warehouse view has pseudonymous respondents and the attr_ columns, never an email
        String csv = mvc.perform(get("/api/campaigns/" + id + "/export?format=csv").with(who)).andReturn().getResponse().getContentAsString();
        assertThat(csv.split("\r?\n")[0]).endsWith("attr_role,attr_segment");
        assertThat(csv).contains(",r-").doesNotContain("example.test");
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

    /**
     * The live LabelHive flow of docs/examples/labeling/README.md: replay the 60 responses, label the "problems" answers as
     * sentiment (the first two as gold), let the "workers" (a fake LabelHive here) answer with gold-labels.csv, pull,
     * and get labeled-problems.csv (row, text, label) and the response_labels rows documented there.
     */
    @Test
    void labelingTheExampleInLabelHiveGivesTheDocumentedLabels() throws Exception {
        ApiHelper api = new ApiHelper(mvc, json);
        RequestPostProcessor who = creator();
        long survey = api.publishedSurvey(who, Files.readString(DIR.resolve("survey.json")));
        JsonNode campaign = api.campaign(who, survey, "\"name\":\"Labeling example (LabelHive)\"");
        String token = campaign.get("shareToken").asText();
        JsonNode form = api.form(token);
        List<JsonNode> rows = lines(DIR.resolve("responses.jsonl"));
        for (JsonNode row : rows) mvc.perform(TestData.submit(token, answers(form, row))).andExpect(status().isCreated());
        long id = campaign.get("id").asLong();
        List<String> submissionOfRow = jdbc.queryForList(
                "select submission_id from user_responses where campaign_id = ? group by submission_id order by min(id)", String.class, id);
        assertThat(submissionOfRow).hasSize(rows.size());

        // the author's gold gold-labels.csv rows for the first two "problems" answers; everything else goes to the workers
        List<String[]> gold = new ArrayList<>();
        for (String l : Files.readAllLines(DIR.resolve("gold-labels.csv")).subList(1, Files.readAllLines(DIR.resolve("gold-labels.csv")).size())) {
            String[] c = l.split(",", -1);
            if (c[1].equals("problems")) gold.add(c);
        }
        var goldInputs = List.of(0, 1).stream().map(i -> new com.example.questionnaire.labelhive.LabelingRunService.GoldInput(
                submissionOfRow.get(Integer.parseInt(gold.get(i)[0])), null, json.createObjectNode().put("choice", gold.get(i)[2]))).toList();
        var run = labeling.create(id, new com.example.questionnaire.labelhive.LabelingRunService.CreateRequest(List.of("problems"),
                com.example.questionnaire.labelhive.LabelPreset.SENTIMENT, null, "Judge how the customer feels about their problem.", 3, goldInputs, null, null),
                new com.example.questionnaire.security.CurrentUser("pau_example", "example", List.of("creator"))).get(0);
        assertThat(run.getState().name()).isEqualTo("RUNNING");
        assertThat(HIVE.units.get(41L)).hasSize(gold.size());

        for (String[] g : gold) {
            String ext = pseudonyms.item(id, submissionOfRow.get(Integer.parseInt(g[0])), "problems");
            HIVE.label(41, ext, "{\"choice\":\"" + g[2] + "\"}", 1.0, 3);
        }
        HIVE.complete(41);
        var done = labeling.pull(run.getId(), new com.example.questionnaire.security.CurrentUser("pau_example", "example", List.of("creator")));
        assertThat(done.getState().name()).isEqualTo("COMPLETED");

        List<String> out = new ArrayList<>(List.of("row,text,label"));
        for (int i = 0; i < rows.size(); i++) {
            String sid = submissionOfRow.get(i);
            var l = labels.findByRunId(run.getId()).stream().filter(x -> x.getSubmissionId().equals(sid)).findFirst();
            if (l.isPresent()) out.add(i + "," + json.writeValueAsString(rows.get(i).get("problems").asText()) + "," + l.get().getLabelText());
        }
        Path file = DIR.resolve("labeled-problems.csv");
        if (Boolean.getBoolean("example.update")) Files.write(file, (String.join("\n", out) + "\n").getBytes(StandardCharsets.UTF_8));
        assertThat(Files.readAllLines(file)).isEqualTo(out);
        assertThat(out).hasSize(gold.size() + 1);
        // what LabelHive was told never includes an id of ours or the people's attributes
        for (String sid : submissionOfRow) assertThat(HIVE.allBodies()).doesNotContain(sid);
        assertThat(HIVE.allBodies()).doesNotContain("segment").doesNotContain("person");
    }
}
