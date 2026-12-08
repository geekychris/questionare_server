package com.example.questionnaire.warehouse;

import com.example.questionnaire.events.EventsFlowBase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End to end against real Nessie + MinIO + Trino: responses submitted through the real links flow
 * outbox -> sink -> Iceberg, and the example queries of docs/examples/warehouse return the values computed here
 * independently. Needs the stack from warehouse/test-stack (scripts/warehouse-stack.sh up wait) and runs with
 * {@code mvn -Pwarehouse-it -Dtest=TrinoWarehouseIT verify}; skips with a message when Trino is not reachable.
 */
@Tag("warehouse-it")
class TrinoWarehouseIT extends EventsFlowBase {

    static final String URL = System.getProperty("warehouse.it.url", System.getenv().getOrDefault("WAREHOUSE_IT_URL", "jdbc:trino://localhost:18080"));
    static final Path QUERIES = Path.of("..", "docs", "examples", "warehouse", "queries");
    static String schemaName;

    @Autowired DimensionSync dims;
    @Autowired ResponseSink sink;
    @Autowired LabelSink labelSink;
    @Autowired com.example.questionnaire.labelhive.ResponseLabelRepository labelRepository;

    @BeforeAll
    static void stackIsUp() {
        try (Connection c = DriverManager.getConnection(URL, "it", null); Statement s = c.createStatement()) {
            s.execute("SELECT 1");
        } catch (Exception e) {
            Assumptions.abort("Trino is not reachable at " + URL + " (" + e.getMessage() + "): start it with scripts/warehouse-stack.sh up wait");
        }
        schemaName = "it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    static List<Map<String, Object>> query(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(URL, "it", null); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            List<Map<String, Object>> out = new ArrayList<>();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                    row.put(rs.getMetaData().getColumnLabel(i).toLowerCase(), rs.getObject(i));
                }
                out.add(row);
            }
            return out;
        }
    }

    long count(String table) throws Exception {
        return ((Number) query("SELECT count(*) AS n FROM iceberg." + schemaName + "." + table).get(0).get("n")).longValue();
    }

    static String docQuery(String file) throws Exception {
        return Files.readString(QUERIES.resolve(file)).replace("iceberg.surveys.", "iceberg." + schemaName + ".");
    }

    static final String NPS_SURVEY = """
            {"title":"Pulse","intro":"d","sections":[{"title":null,"questions":[
              {"qid":"nps","type":"NPS","text":"NPS","required":true},
              {"qid":"why","type":"SHORT_TEXT","text":"Why","required":false}]}]}""";

    void answerNps(String token, int score, String why) throws Exception {
        JsonNode qs = personalForm(token).get("sections").get(0).get("questions");
        submitPersonal(token, "{\"answers\":[{\"questionId\":" + qs.get(0).get("id") + ",\"value\":\"" + score + "\"},{\"questionId\":"
                + qs.get(1).get("id") + ",\"text\":" + api.quote(why) + "}]}").andExpect(status().isCreated());
    }

    @Test
    void endToEndTablesIdempotencyEvolutionAndTheDocumentedQueries() throws Exception {
        WarehouseProperties props = new WarehouseProperties();
        props.setUrl(URL);
        props.setUser("it");
        props.setSchema(schemaName);
        props.setLagSeconds(0);
        LakeWriter lake = new TrinoLakeWriter(new TrinoClient(props), props, WarehouseTables.MIGRATIONS);
        WarehouseScheduler scheduler = new WarehouseScheduler(props, dims, sink, null, labelSink);

        // Survey v1: campaign A (4 people, 3 answer) and campaign B (2 people, 2 answer).
        long survey = api.publishedSurvey(CREATOR, NPS_SURVEY);
        // the helper builds campaigns from the lunch survey, so create these through the API directly
        String a = sendCampaign(survey, "A", "Ann,ann1@example.com,beta\nBo,bo1@example.com,beta\nCy,cy1@example.com,gold\nDi,di1@example.com,gold\n");
        long campaignA = Long.parseLong(a);
        answerNps(tokenSentTo("ann1@example.com"), 10, "great");
        answerNps(tokenSentTo("bo1@example.com"), 3, "slow");
        answerNps(tokenSentTo("cy1@example.com"), 9, "good");
        String b = sendCampaign(survey, "B", "Ed,ed1@example.com,gold\nFay,fay1@example.com,free\n");
        answerNps(tokenSentTo("ed1@example.com"), 6, "meh");
        answerNps(tokenSentTo("fay1@example.com"), 8, "fine");

        assertThat(scheduler.runOnce(lake)).isTrue();
        assertThat(count("responses")).isEqualTo(5);
        assertThat(count("answers")).isEqualTo(10);
        assertThat(count("campaigns")).isEqualTo(2);
        assertThat(count("recipients")).isEqualTo(6);
        assertThat(query("SELECT count(*) AS n FROM iceberg." + schemaName + ".\"responses$snapshots\"").get(0).get("n")).isNotNull();

        // running again adds no rows
        assertThat(scheduler.runOnce(lake)).isTrue();
        assertThat(count("responses")).isEqualTo(5);
        assertThat(count("answers")).isEqualTo(10);
        assertThat(count("recipients")).isEqualTo(6);

        // Survey v2 adds a question: it loads next to v1 with no DDL.
        JsonNode doc = json.readTree(mvc.perform(post("/api/surveys/" + survey + "/versions").with(CREATOR).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        ((ArrayNode) doc.get("sections").get(0).get("questions")).add(json.createObjectNode().put("qid", "pay").put("machineName", "pay").put("type", "YES_NO").put("text", "Pay more").put("required", false));
        mvc.perform(put("/api/surveys/" + survey + "/draft").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(doc))).andExpect(status().isOk());
        mvc.perform(post("/api/surveys/" + survey + "/publish").with(CREATOR).with(csrf())).andExpect(status().isOk());
        JsonNode list = importList(CREATOR, "C list", "name,email,segment\nGus,gus1@example.com,beta\n");
        long campaignC = api.campaign(CREATOR, survey, "\"name\":\"C\",\"surveyVersion\":2,\"carryAttributes\":true").get("id").asLong();
        sync(CREATOR, campaignC, list.get("list").get("id").asLong());
        send(CREATOR, campaignC, "invite");
        drain();
        String tc = tokenSentTo("gus1@example.com");
        JsonNode qs = personalForm(tc).get("sections").get(0).get("questions");
        submitPersonal(tc, "{\"answers\":[{\"questionId\":" + qs.get(0).get("id") + ",\"value\":\"9\"},{\"questionId\":" + qs.get(2).get("id")
                + ",\"value\":\"yes\"}]}").andExpect(status().isCreated());
        assertThat(scheduler.runOnce(lake)).isTrue();
        assertThat(count("responses")).isEqualTo(6);
        assertThat(query("SELECT count(*) AS n FROM iceberg." + schemaName + ".questions WHERE machine_name = 'pay'").get(0).get("n")).isEqualTo(1L);
        assertThat(count("questions")).isEqualTo(5); // v1: nps, why; v2: nps, why, pay

        // Response rate by campaign: A 3 of 4 (75.0), B 2 of 2 (100.0), C 1 of 1 (100.0).
        List<Map<String, Object>> rates = query(docQuery("response-rate-by-campaign.sql"));
        assertThat(rates).extracting(r -> ((Number) r.get("campaign_id")).longValue()).containsExactly(campaignA, Long.parseLong(b), campaignC);
        assertThat(rates).extracting(r -> ((Number) r.get("response_rate_pct")).doubleValue()).containsExactly(75.0, 100.0, 100.0);

        // NPS by segment (promoters 9-10, detractors 0-6), computed here from the answers given:
        // beta: 10, 3, 9 -> 2 promoters, 1 detractor of 3 -> 33.3 ; gold: 9, 6 -> 1 promoter, 1 detractor of 2 -> 0.0 ; free: 8 -> 0.0
        Map<String, Double> nps = new LinkedHashMap<>();
        for (Map<String, Object> r : query(docQuery("nps-by-segment.sql"))) {
            nps.put(String.valueOf(r.get("segment")), ((Number) r.get("nps")).doubleValue());
        }
        assertThat(nps).containsEntry("beta", 33.3).containsEntry("gold", 0.0).containsEntry("free", 0.0);

        // the rest of the documented queries parse and run
        query(docQuery("free-text-for-labeling.sql"));
    }

    /**
     * SURVEY-5: labels written by the sink join to responses on response_id in real Trino, carry agreement and the gold flag,
     * and writing them again adds no rows. A warehouse created before SURVEY-5 (version 1) also upgrades.
     */
    @Test
    void labelsJoinToResponsesOnResponseIdAndRewritingAddsNoRows() throws Exception {
        WarehouseProperties props = new WarehouseProperties();
        props.setUrl(URL);
        props.setUser("it");
        props.setSchema(schemaName + "_lbl");
        props.setLagSeconds(0);
        TrinoClient trino = new TrinoClient(props);
        // a v1 warehouse: the tables exist without response_labels and the version table says 1
        new TrinoLakeWriter(trino, props, List.of()).ensureSchema();
        trino.execute("DROP TABLE iceberg." + props.getSchema() + ".response_labels");
        trino.execute("DELETE FROM iceberg." + props.getSchema() + ".warehouse_schema_version WHERE version = 2");
        LakeWriter lake = new TrinoLakeWriter(trino, props, WarehouseTables.MIGRATIONS);   // upgrades to v2
        WarehouseScheduler scheduler = new WarehouseScheduler(props, dims, sink, null, labelSink);

        JsonNode c = campaign(CREATOR, null);
        String token = c.get("shareToken").asText();
        submitOpen(token, "Great lunch");
        submitOpen(token, "Too cold");
        long campaignId = c.get("id").asLong();
        List<String> ids = jdbc.queryForList("select distinct submission_id from user_responses where campaign_id = ?", String.class, campaignId);
        assertThat(ids).hasSize(2);
        String[] text = {"Great lunch", "Too cold"};
        String[] label = {"positive", "negative"};
        for (int i = 0; i < 2; i++) {
            String sid = jdbc.queryForObject("select submission_id from user_responses where text_response = ? and campaign_id = ?", String.class, text[i], campaignId);
            var l = new com.example.questionnaire.labelhive.ResponseLabel();
            l.setRunId(7L);
            l.setCampaignId(campaignId);
            l.setSubmissionId(sid);
            l.setQuestion("why");
            l.setTemplateType("MULTIPLE_CHOICE");
            l.setLabelText(label[i]);
            l.setLabelJson("{\"choice\":\"" + label[i] + "\"}");
            l.setAgreement(i == 0 ? 1.0 : 0.67);
            l.setJudgments(3);
            l.setGold(i == 0);
            l.setGoldCorrect(i == 0 ? Boolean.TRUE : null);
            l.setStatus(com.example.questionnaire.labelhive.ResponseLabel.Status.FINAL);
            labelRepository.save(l);
        }

        assertThat(scheduler.runOnce(lake)).isTrue();
        String t = "iceberg." + props.getSchema() + ".";
        List<Map<String, Object>> joined = query("SELECT r.response_id, l.label, l.agreement, l.is_gold, l.gold_correct, l.status, a.value AS text FROM " + t
                + "responses r JOIN " + t + "response_labels l ON l.response_id = r.response_id JOIN " + t
                + "answers a ON a.response_id = r.response_id AND a.question = l.question ORDER BY l.label DESC");
        assertThat(joined).hasSize(2);
        assertThat(joined.get(0)).containsEntry("label", "positive").containsEntry("text", "Great lunch").containsEntry("is_gold", true).containsEntry("gold_correct", true)
                .containsEntry("status", "FINAL");
        assertThat(((Number) joined.get(0).get("agreement")).doubleValue()).isEqualTo(1.0);
        assertThat(joined.get(1)).containsEntry("label", "negative").containsEntry("text", "Too cold").containsEntry("is_gold", false);

        // re-running the sink, even with the sync marker lost, duplicates nothing
        for (var l : labelRepository.findAll()) { l.setWarehouseSyncedAt(null); labelRepository.save(l); }
        assertThat(scheduler.runOnce(lake)).isTrue();
        assertThat(((Number) query("SELECT count(*) AS n FROM " + t + "response_labels").get(0).get("n")).longValue()).isEqualTo(2);
        assertThat(((Number) query("SELECT count(*) AS n FROM " + t + "warehouse_schema_version WHERE version = 2").get(0).get("n")).longValue()).isEqualTo(1);
    }

    /** A campaign on {@code survey} sent to the people in {@code csv}; returns its id. */
    String sendCampaign(long survey, String name, String csv) throws Exception {
        JsonNode list = importList(CREATOR, "List " + name, "name,email,segment\n" + csv);
        long id = api.campaign(CREATOR, survey, "\"name\":\"" + name + "\",\"carryAttributes\":true").get("id").asLong();
        sync(CREATOR, id, list.get("list").get("id").asLong());
        send(CREATOR, id, "invite");
        drain();
        return String.valueOf(id);
    }
}
