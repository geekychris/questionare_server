package com.example.questionnaire.warehouse;

import com.example.questionnaire.labelhive.FakeLabelHive;
import com.example.questionnaire.labelhive.LabelPreset;
import com.example.questionnaire.labelhive.LabelingFlowBase;
import com.example.questionnaire.labelhive.LabelingRun;
import com.example.questionnaire.labelhive.ResponseLabel;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Labels reach the warehouse's response_labels table and join to responses on response_id. */
@TestPropertySource(properties = {"app.events.enabled=true", "app.warehouse.lag-seconds=0"})
class ResponseLabelsWarehouseTest extends LabelingFlowBase {

    @Autowired DimensionSync dims;
    @Autowired ResponseSink sink;
    @Autowired LabelSink labelSink;

    LabelingRun labelled() throws Exception {
        long id = openCampaignWith("Great lunch", "Too cold", "Fine");
        LabelingRun run = labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);
        HIVE.units.get(41L).forEach((ext, u) -> {
            String text = u.get("payload").get("text").asText();
            HIVE.label(41, ext, "{\"choice\":\"" + (text.startsWith("Great") ? "positive" : text.startsWith("Too") ? "negative" : "neutral") + "\"}", 1.0, 3);
        });
        HIVE.complete(41);
        return labeling.pull(run.getId(), OWNER_USER);
    }

    @Test
    void aV1WarehouseUpgradesToV2WithOnlyTheNewTable() {
        RecordingSql sql = new RecordingSql();
        sql.version = 1;                                       // a warehouse created before SURVEY-5
        new TrinoLakeWriter(sql, new WarehouseProperties(), WarehouseTables.MIGRATIONS).ensureSchema();
        assertThat(sql.statements).filteredOn(s -> s.startsWith("CREATE TABLE")).hasSize(2)  // the version table and response_labels
                .anyMatch(s -> s.startsWith("CREATE TABLE IF NOT EXISTS iceberg.surveys.response_labels (response_id varchar, question varchar, labeling_run_id bigint,"))
                .noneMatch(s -> s.contains(".responses") || s.contains(".answers"));
        assertThat(sql.version).isEqualTo(2);
        int before = sql.statements.size();
        new TrinoLakeWriter(sql, new WarehouseProperties(), WarehouseTables.MIGRATIONS).ensureSchema();   // a restart
        assertThat(sql.statements.subList(before, sql.statements.size())).noneMatch(s -> s.contains("response_labels ("));
    }

    @Test
    void aFreshWarehouseHasTheTableAndSqlRendersAMergeKeyedByResponseQuestionRun() throws Exception {
        RecordingSql sql = new RecordingSql();
        TrinoLakeWriter w = new TrinoLakeWriter(sql, new WarehouseProperties(), WarehouseTables.MIGRATIONS);
        w.ensureSchema();
        assertThat(sql.statements).filteredOn(s -> s.startsWith("CREATE TABLE IF NOT EXISTS iceberg.surveys.response_labels (")).isNotEmpty();
        assertThat(sql.version).isEqualTo(2);

        labelled();
        sql.statements.clear();
        labelSink.sync(w);
        assertThat(sql.statements).hasSize(1);
        String merge = sql.statements.get(0);
        assertThat(merge).startsWith("MERGE INTO iceberg.surveys.response_labels t USING")
                .contains("ON t.response_id = s.response_id AND t.question = s.question AND t.labeling_run_id = s.labeling_run_id")
                .contains("WHEN MATCHED AND t.row_hash <> s.row_hash THEN UPDATE SET")
                .contains("'positive'").contains("CAST(1.0 AS double)");
    }

    @Test
    void labelRowsReachTheLakeIdempotentlyAndOnlyOnce() throws Exception {
        LabelingRun run = labelled();
        assertThat(labels.findByRunId(run.getId())).allMatch(l -> l.getWarehouseSyncedAt() == null);

        InMemoryLake lake = new InMemoryLake();
        assertThat(labelSink.sync(lake)).isEqualTo(3);
        assertThat(lake.dims.get("response_labels")).hasSize(3);
        assertThat(labels.findByRunId(run.getId())).allMatch(l -> l.getWarehouseSyncedAt() != null);
        assertThat(labelSink.sync(lake)).isZero();                 // nothing new: nothing written
        int writes = lake.writes;

        // lost marker (e.g. restored database): rewriting the same labels adds no rows
        for (ResponseLabel l : labels.findByRunId(run.getId())) { l.setWarehouseSyncedAt(null); labels.save(l); }
        labelSink.sync(lake);
        assertThat(lake.dims.get("response_labels")).hasSize(3);
        assertThat(lake.writes).isGreaterThan(writes);
    }

    @Test
    void withoutAWarehouseTheLabelsStayUnsynced() throws Exception {
        LabelingRun run = labelled();
        WarehouseScheduler off = new WarehouseScheduler(new WarehouseProperties(), dims, sink, null, labelSink);
        off.tick();
        assertThat(off.runNow()).isFalse();
        assertThat(labels.findByRunId(run.getId())).allMatch(l -> l.getWarehouseSyncedAt() == null);
        // and a pass with a writer picks them up, after the responses
        InMemoryLake lake = new InMemoryLake();
        assertThat(off.runOnce(lake)).isTrue();
        assertThat(lake.dims.get("response_labels")).hasSize(3);
        assertThat(labels.findByRunId(run.getId())).allMatch(l -> l.getWarehouseSyncedAt() != null);
    }

    @Test
    void joiningResponsesToLabelsOnResponseIdReturnsEachResponseWithItsLabel() throws Exception {
        LabelingRun run = labelled();
        InMemoryLake lake = new InMemoryLake();
        dims.sync(lake);
        sink.drain(lake, 10);
        labelSink.sync(lake);

        // SELECT r.response_id, a.value AS text, l.label, l.agreement, l.is_gold
        //   FROM responses r JOIN response_labels l ON l.response_id = r.response_id
        //   JOIN answers a ON a.response_id = r.response_id AND a.question = l.question
        List<Map<String, Object>> joined = new ArrayList<>();
        for (Map<String, Object> l : lake.dims.get("response_labels").values()) {
            var r = lake.responses.get(String.valueOf(l.get("response_id")));
            if (r == null) continue;
            String text = lake.answersOf(r.responseId()).get(String.valueOf(l.get("question")));
            joined.add(Map.of("response_id", r.responseId(), "text", text, "label", l.get("label"), "agreement", l.get("agreement"),
                    "is_gold", l.get("is_gold"), "status", l.get("status"), "campaign_id", l.get("campaign_id")));
        }
        assertThat(joined).hasSize(3);
        assertThat(joined).extracting(j -> j.get("text") + "=" + j.get("label")).containsExactlyInAnyOrder("Great lunch=positive", "Too cold=negative", "Fine=neutral");
        assertThat(joined).allSatisfy(j -> {
            assertThat(j.get("agreement")).isEqualTo(1.0);
            assertThat(j.get("is_gold")).isEqualTo(false);
            assertThat(j.get("status")).isEqualTo("FINAL");
            assertThat(j.get("campaign_id")).isEqualTo(run.getCampaignId());
        });
        // the label rows carry no respondent identity
        lake.dims.get("response_labels").values().forEach(r -> assertThat(r.keySet()).doesNotContain("respondent_id", "email", "attributes"));
        assertThat(FakeLabelHive.TOKEN).isNotBlank();
    }
}
