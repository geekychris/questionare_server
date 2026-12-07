package com.example.questionnaire.warehouse;

import com.example.questionnaire.events.EventOutboxRepository;
import com.example.questionnaire.support.TestData;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** The demo data in docs/examples/warehouse is valid against the contract and loads through the real sink. */
@SpringBootTest
@TestPropertySource(properties = {"app.events.enabled=true", "app.pseudonym.salt=test-salt", "app.warehouse.lag-seconds=0"})
class SeedExampleTest {

    static final Path DIR = Path.of("..", "docs", "examples", "warehouse");

    @Autowired EventOutboxRepository outbox;
    @Autowired WarehouseCheckpointRepository checkpoints;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    @Test
    void theSeedEventsValidateAndLoadAndTheSinkReloadIsANoOp() throws Exception {
        TestData.clean(jdbc);
        JsonSchema schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(ResponseContract.schemaJson());
        int n = 0;
        for (String line : Files.readAllLines(DIR.resolve("seed-events.jsonl"))) {
            JsonNode env = json.readTree(line);
            assertThat(schema.validate(env.get("data"))).as(line).isEmpty();
            assertThat(env.get("dataschema").asText()).endsWith("survey-response/1");
            n++;
        }
        assertThat(n).isBetween(190, 210);

        WarehouseProperties props = new WarehouseProperties();
        props.setLagSeconds(0);
        SeedEventsRunner runner = new SeedEventsRunner(outbox, json, null, null);
        assertThat(runner.load(DIR.resolve("seed-events.jsonl"))).isEqualTo(n);
        assertThat(runner.load(DIR.resolve("seed-events.jsonl"))).isZero(); // idempotent

        InMemoryLake lake = new InMemoryLake();
        ResponseSink sink = new ResponseSink(outbox, checkpoints, json, props);
        sink.drain(lake, 100);
        assertThat(lake.responses).hasSize(n);
        long v2 = lake.responses.values().stream().filter(r -> r.surveyVersion() == 2).count();
        assertThat(v2).isEqualTo(60);
        assertThat(lake.answers.stream().filter(a -> a.question().equals("would_pay_more"))).hasSize(60);
        assertThat(sink.drain(lake, 100)).isZero();
        // the demo dimension SQL names only tables of the contract
        String sql = Files.readString(DIR.resolve("seed-dimensions.sql"));
        for (String table : java.util.regex.Pattern.compile("iceberg\\.surveys\\.(\\w+)").matcher(sql).results().map(m -> m.group(1)).distinct().toList()) {
            assertThat(WarehouseTables.ALL).extracting(WarehouseTables.Table::name).contains(table);
        }
    }
}
