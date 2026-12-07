package com.example.questionnaire.export;

import com.example.questionnaire.dto.CampaignDTO;
import com.example.questionnaire.service.CampaignService;
import com.example.questionnaire.support.TestData;
import com.example.questionnaire.survey.SurveyDocument;
import com.example.questionnaire.survey.SurveyDocument.QuestionDoc;
import com.example.questionnaire.survey.SurveyService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.ArrayList;
import java.util.List;

import static com.example.questionnaire.support.TestData.OWNER;
import static com.example.questionnaire.support.TestData.q;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ExportApiTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    SurveyService surveys;
    @Autowired
    CampaignService campaigns;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ObjectMapper json;

    static RequestPostProcessor as(String sub, String role) {
        return oidcLogin().authorities(new SimpleGrantedAuthority("ROLE_" + role.toUpperCase()))
                .idToken(t -> t.subject(sub).claim("preferred_username", sub));
    }

    static final RequestPostProcessor OWNER_SESSION = as("pau_owner", "creator");
    static final RequestPostProcessor OTHER_SESSION = as("pau_other", "creator");
    static final RequestPostProcessor ADMIN_SESSION = as("pau_admin", "admin");

    @BeforeEach
    void clean() {
        TestData.clean(jdbc);
    }

    SurveyDocument survey() {
        return TestData.doc("Product", q("colour", "SINGLE_CHOICE", "Colour", false, "Red", "Blue"),
                q("tags", "MULTIPLE_CHOICE", "Tags", false, "Fast", "Cheap", "Nice"),
                TestData.rating("score", "Score", 5, false),
                q("how", "OTHER", "How did you hear", false, "Friend", "Elsewhere!"),
                q("said", "LONG_TEXT", "What do you think, really?", false));
    }

    CampaignDTO campaign(SurveyDocument published) {
        return TestData.campaign(campaigns, published.id(), OWNER, false);
    }

    /** Submits one response with the given answers (qid → JSON member body). */
    void answer(CampaignDTO c, String colour, String[] tags, int score, String said) throws Exception {
        JsonNode form = json.readTree(mvc.perform(get("/r/" + c.getShareToken() + "/form")).andReturn().getResponse().getContentAsString());
        JsonNode qs = form.get("sections").get(0).get("questions");
        List<String> parts = new ArrayList<>();
        parts.add("{\"questionId\":" + qs.get(0).get("id") + ",\"optionId\":" + optionId(qs.get(0), colour) + "}");
        List<String> ids = new ArrayList<>();
        for (String t : tags) {
            ids.add(String.valueOf(optionId(qs.get(1), t)));
        }
        parts.add("{\"questionId\":" + qs.get(1).get("id") + ",\"optionIds\":[" + String.join(",", ids) + "]}");
        parts.add("{\"questionId\":" + qs.get(2).get("id") + ",\"value\":\"" + score + "\"}");
        parts.add("{\"questionId\":" + qs.get(3).get("id") + ",\"optionId\":" + optionId(qs.get(3), "elsewhere") + ",\"otherText\":\"a poster\"}");
        parts.add("{\"questionId\":" + qs.get(4).get("id") + ",\"text\":" + json.writeValueAsString(said) + "}");
        mvc.perform(TestData.submit(c.getShareToken(), "{\"answers\":[" + String.join(",", parts) + "]}")).andExpect(status().isCreated());
    }

    long optionId(JsonNode q, String value) {
        for (JsonNode o : q.get("options")) {
            if (o.get("value").asText().equals(value)) {
                return o.get("id").asLong();
            }
        }
        throw new IllegalArgumentException(value);
    }

    MvcResult export(long id, String query, RequestPostProcessor who) throws Exception {
        return mvc.perform(get("/api/campaigns/" + id + "/export" + query).with(who)).andExpect(status().isOk()).andReturn();
    }

    static List<List<String>> csv(String text) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else if (ch == '"') {
                    quoted = false;
                } else {
                    cell.append(ch);
                }
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == ',') {
                row.add(cell.toString());
                cell.setLength(0);
            } else if (ch == '\n') {
                row.add(cell.toString().replace("\r", ""));
                cell.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
            } else {
                cell.append(ch);
            }
        }
        return rows;
    }

    @Test
    void wideCsvUsesMachineNamesAsColumns() throws Exception {
        CampaignDTO c = campaign(TestData.published(surveys, OWNER, survey()));
        answer(c, "blue", new String[]{"fast", "nice"}, 4, "Loved it, truly");
        answer(c, "red", new String[]{"cheap"}, 2, "Meh");

        MvcResult r = export(c.getId(), "", OWNER_SESSION);
        assertThat(r.getResponse().getContentType()).startsWith("text/csv");
        List<List<String>> rows = csv(r.getResponse().getContentAsString());
        assertThat(rows).hasSize(3);
        assertThat(rows.get(0)).containsExactly("submission_id", "campaign_id", "survey_id", "survey_version", "submitted_at", "respondent",
                "colour", "tags", "score", "how_did_you_hear", "how_did_you_hear_other", "what_do_you_think_really");
        List<String> first = rows.get(1);
        assertThat(first.get(1)).isEqualTo(String.valueOf(c.getId()));
        assertThat(first.get(3)).isEqualTo("1");
        assertThat(first.get(5)).isEmpty(); // anonymous: no respondent
        assertThat(first.get(6)).isEqualTo("blue");
        assertThat(first.get(7)).isEqualTo("[\"fast\",\"nice\"]"); // multi-select as a JSON array
        assertThat(first.get(8)).isEqualTo("4");
        assertThat(first.get(9)).isEqualTo("elsewhere");
        assertThat(first.get(10)).isEqualTo("a poster");
        assertThat(first.get(11)).isEqualTo("Loved it, truly");
    }

    @Test
    void columnsStayTheSameWhenWordingChangesAndTheSurveyIsRepublished() throws Exception {
        SurveyDocument v1 = TestData.published(surveys, OWNER, survey());
        CampaignDTO c = campaign(v1);
        answer(c, "blue", new String[]{"fast"}, 5, "one");
        SurveyDocument d2 = surveys.newVersion(v1.id(), OWNER);
        List<QuestionDoc> qs = new ArrayList<>(d2.allQuestions());
        QuestionDoc first = qs.get(0);
        qs.set(0, new QuestionDoc(first.qid(), null, first.type(), "Which colour do you prefer?", false, null, null, first.options()));
        qs.add(q("price", "SHORT_TEXT", "Price?", false));
        surveys.saveDraft(v1.id(), TestData.doc(d2.title(), qs.toArray(new QuestionDoc[0])), OWNER);
        surveys.publish(v1.id(), OWNER);
        campaigns.upgrade(c.getId(), null, OWNER);
        answer(c, "red", new String[]{"nice"}, 1, "two");

        List<List<String>> rows = csv(export(c.getId(), "", OWNER_SESSION).getResponse().getContentAsString());
        assertThat(rows.get(0)).contains("colour").doesNotContain("which_colour_do_you_prefer").endsWith("what_do_you_think_really", "price");
        assertThat(rows.get(1).get(3)).isEqualTo("1");
        assertThat(rows.get(2).get(3)).isEqualTo("2");
        assertThat(rows.get(2).get(rows.get(0).indexOf("colour"))).isEqualTo("red");
        assertThat(rows.get(1).get(rows.get(0).indexOf("price"))).isEmpty();

        JsonNode schema = json.readTree(mvc.perform(get("/api/surveys/" + v1.id() + "/schema").with(OWNER_SESSION))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        JsonNode cols = schema.get("columns");
        assertThat(cols.get(0).get("name").asText()).isEqualTo("colour");
        assertThat(cols.get(0).get("firstSeenVersion").asInt()).isEqualTo(1);
        assertThat(cols.get(0).get("text").asText()).isEqualTo("Which colour do you prefer?");
        JsonNode price = null;
        for (JsonNode col : cols) {
            if (col.get("name").asText().equals("price")) {
                price = col;
            }
        }
        assertThat(price).isNotNull();
        assertThat(price.get("firstSeenVersion").asInt()).isEqualTo(2);
        assertThat(schema.get("jsonSchema").get("properties").has("tags")).isTrue();
        assertThat(schema.get("jsonSchema").get("properties").get("score").get("type").toString()).contains("integer");
        assertThat(schema.get("fixedColumns").get(0).asText()).isEqualTo("submission_id");
    }

    @Test
    void cursorPagingReturnsOnlyNewerSubmissionsWithoutDuplicates() throws Exception {
        CampaignDTO c = campaign(TestData.published(surveys, OWNER, survey()));
        for (int i = 0; i < 5; i++) {
            answer(c, i % 2 == 0 ? "red" : "blue", new String[]{"fast"}, 1 + i % 5, "answer " + i);
        }
        List<String> seen = new ArrayList<>();
        String cursor = "0";
        int pages = 0;
        while (cursor != null && pages < 10) {
            MvcResult r = export(c.getId(), "?format=jsonl&limit=2&after=" + cursor, OWNER_SESSION);
            String body = r.getResponse().getContentAsString();
            for (String line : body.split("\n")) {
                if (!line.isBlank()) {
                    seen.add(json.readTree(line).get("submission_id").asText());
                }
            }
            String next = r.getResponse().getHeader("X-Next-Cursor");
            cursor = next == null || next.isEmpty() ? null : next;
            pages++;
        }
        assertThat(seen).hasSize(5).doesNotHaveDuplicates();
        assertThat(pages).isGreaterThanOrEqualTo(3);

        // a poller that has everything gets nothing; a new response shows up alone
        long last = jdbc.queryForObject("select min(id) from user_responses where submission_id = ?", Long.class, seen.get(4));
        assertThat(export(c.getId(), "?format=jsonl&after=" + last, OWNER_SESSION).getResponse().getContentAsString()).isBlank();
        answer(c, "red", new String[]{"nice"}, 3, "late");
        String newer = export(c.getId(), "?format=jsonl&after=" + last, OWNER_SESSION).getResponse().getContentAsString();
        assertThat(newer.strip().split("\n")).hasSize(1);
        assertThat(json.readTree(newer.strip()).get("what_do_you_think_really").asText()).isEqualTo("late");
    }

    @Test
    void jsonlHasOneObjectPerSubmissionAndLongShapeOnePerAnswer() throws Exception {
        CampaignDTO c = campaign(TestData.published(surveys, OWNER, survey()));
        answer(c, "blue", new String[]{"fast", "nice"}, 4, "x");
        answer(c, "red", new String[]{"cheap"}, 2, "y");

        String[] lines = export(c.getId(), "?format=jsonl", OWNER_SESSION).getResponse().getContentAsString().strip().split("\n");
        assertThat(lines).hasSize(2);
        JsonNode one = json.readTree(lines[0]);
        assertThat(one.get("tags").isArray()).isTrue();
        assertThat(one.get("tags").get(1).asText()).isEqualTo("nice");
        assertThat(one.get("score").asInt()).isEqualTo(4);
        assertThat(one.get("respondent").isNull()).isTrue();
        assertThat(one.get("survey_version").asInt()).isEqualTo(1);

        String[] longLines = export(c.getId(), "?format=jsonl&shape=long", OWNER_SESSION).getResponse().getContentAsString().strip().split("\n");
        assertThat(longLines).hasSize(11); // 6 rows in the first submission (multi-select has two), 5 in the second
        JsonNode firstRow = json.readTree(longLines[0]);
        assertThat(firstRow.get("question").asText()).isEqualTo("colour");
        assertThat(firstRow.get("value").asText()).isEqualTo("blue");

        List<List<String>> longCsv = csv(export(c.getId(), "?shape=long", OWNER_SESSION).getResponse().getContentAsString());
        assertThat(longCsv.get(0)).contains("question", "value");
        assertThat(longCsv).hasSize(longLines.length + 1);
    }

    @Test
    void labelhiveEmitsOneTaskPerTextAnswer() throws Exception {
        CampaignDTO c = campaign(TestData.published(surveys, OWNER, survey()));
        answer(c, "blue", new String[]{"fast"}, 4, "Great battery");
        answer(c, "red", new String[]{"cheap"}, 2, "   ");
        answer(c, "red", new String[]{"nice"}, 3, "Too pricey");
        String body = export(c.getId(), "?format=labelhive", OWNER_SESSION).getResponse().getContentAsString();
        String[] lines = body.strip().split("\n");
        assertThat(lines).hasSize(2); // the blank answer is not a task
        JsonNode t = json.readTree(lines[0]);
        assertThat(t.get("id").asText()).startsWith("q-" + c.getId() + "-");
        assertThat(t.get("source").asText()).isEqualTo("questionnaire");
        assertThat(t.get("data").get("text").asText()).isEqualTo("Great battery");
        assertThat(t.get("data").get("field").asText()).isEqualTo("what_do_you_think_really");
        assertThat(t.get("data").get("survey").asText()).isEqualTo("product");
        assertThat(t.get("data").get("campaign").asLong()).isEqualTo(c.getId());
        assertThat(t.get("data").get("survey_version").asInt()).isEqualTo(1);
        assertThat(t.get("data").get("submission_id").asText()).isNotBlank();
        assertThat(t.get("label_schema").get("fields").get(0).get("classes")).hasSize(3);
        assertThat(t.get("metadata").get("question").asText()).isEqualTo("What do you think, really?");

        // ?field= picks the question to label, any type that has text
        String other = export(c.getId(), "?format=labelhive&field=how_did_you_hear", OWNER_SESSION).getResponse().getContentAsString();
        assertThat(json.readTree(other.strip().split("\n")[0]).get("data").get("text").asText()).isEqualTo("a poster");
    }

    @Test
    void respondentIsExportedOnlyWhenLoginWasRequired() throws Exception {
        SurveyDocument s = TestData.published(surveys, OWNER, TestData.lunch());
        CampaignDTO c = TestData.campaign(campaigns, s.id(), OWNER, true);
        var respondent = oidcLogin().authorities(new SimpleGrantedAuthority("ROLE_RESPONDENT")).idToken(t -> t.subject("sub-9").claim("preferred_username", "rita"));
        var api = new com.example.questionnaire.support.ApiHelper(mvc, json);
        JsonNode form = json.readTree(mvc.perform(get("/r/" + c.getShareToken() + "/form").with(respondent)).andReturn().getResponse().getContentAsString());
        mvc.perform(TestData.submit(c.getShareToken(), api.lunchAnswers(form, "hi")).with(respondent)).andExpect(status().isCreated());
        String line = export(c.getId(), "?format=jsonl", OWNER_SESSION).getResponse().getContentAsString().strip();
        assertThat(json.readTree(line).get("respondent").asText()).isEqualTo("user:sub-9");
    }

    @Test
    void exportNeedsAuthAndOwnership() throws Exception {
        CampaignDTO c = campaign(TestData.published(surveys, OWNER, survey()));
        mvc.perform(get("/api/campaigns/" + c.getId() + "/export")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/campaigns/" + c.getId() + "/export").with(OTHER_SESSION)).andExpect(status().isNotFound());
        mvc.perform(get("/api/surveys/" + c.getSurveyId() + "/schema").with(OTHER_SESSION)).andExpect(status().isNotFound());
        mvc.perform(get("/api/campaigns/" + c.getId() + "/export").with(ADMIN_SESSION)).andExpect(status().isOk());
        mvc.perform(get("/api/campaigns/" + c.getId() + "/export").with(as("pau_r", "respondent"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/campaigns/" + c.getId() + "/export?format=xml").with(OWNER_SESSION)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/campaigns/999999/export").with(OWNER_SESSION)).andExpect(status().isNotFound());
    }

    @Test
    void csvCellsThatLookLikeFormulasAreDefused() {
        assertThat(ExportService.csv("=SUM(A1)")).isEqualTo("'=SUM(A1)");
        assertThat(ExportService.csv("-5")).isEqualTo("-5");
        assertThat(ExportService.csv("a,b")).isEqualTo("\"a,b\"");
        assertThat(ExportService.csv("+1+1")).isEqualTo("'+1+1");
        assertThat(ExportService.csv("-1+2")).isEqualTo("'-1+2");
        assertThat(ExportService.csv("@cmd")).isEqualTo("'@cmd");
        assertThat(ExportService.csv("\t=1+1")).isEqualTo("'\t=1+1");
        assertThat(ExportService.csv("\r=1+1")).isEqualTo("\"'\r=1+1\"");
        assertThat(ExportService.csv("-1.5")).isEqualTo("-1.5");
        assertThat(ExportService.csv("a\t=1")).isEqualTo("a\t=1");
    }
}
