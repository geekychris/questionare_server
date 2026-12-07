package com.example.questionnaire.contract;

import com.example.questionnaire.events.EventsFlowBase;
import com.example.questionnaire.warehouse.ResponseContract;
import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The committed contract files equal the generated ones. Regenerate with
 * {@code mvn -Dcontract.write=true test -Dtest=ResponseContractTest}.
 */
class ResponseContractTest extends EventsFlowBase {

    static final Path DIR = Path.of("..", "docs", "contract");

    @Test
    void theCommittedFilesAreTheGeneratedOnes() throws Exception {
        Path schema = DIR.resolve("survey-response.v1.schema.json");
        Path tables = DIR.resolve("warehouse-tables.md");
        if (Boolean.getBoolean("contract.write")) {
            Files.createDirectories(DIR);
            Files.writeString(schema, ResponseContract.schemaJson());
            Files.writeString(tables, ResponseContract.tablesMarkdown());
        }
        assertThat(Files.readString(schema)).as("run: mvn -Dcontract.write=true test -Dtest=ResponseContractTest").isEqualTo(ResponseContract.schemaJson());
        assertThat(Files.readString(tables)).isEqualTo(ResponseContract.tablesMarkdown());
    }

    @Test
    void everyPropertyIsClassifiedAndPiiFieldsHaveTheRightClass() throws Exception {
        JsonNode s = json.readTree(ResponseContract.schemaJson());
        List<String> unclassified = new ArrayList<>();
        walk(s.get("properties"), "", unclassified);
        assertThat(unclassified).isEmpty();
        assertThat(s.at("/properties/respondentId/x-pii").asText()).isEqualTo("pseudonymous-identifier");
        assertThat(s.at("/properties/attributes/x-pii").asText()).isEqualTo("quasi-identifier");
        assertThat(s.at("/properties/answers/x-pii").asText()).isEqualTo("may-contain-pii");
        assertThat(s.at("/properties/responseId/x-pii").asText()).isEqualTo("none");
        assertThat(ResponseContract.propertyNames()).doesNotContain("email", "name", "emailAddress", "sub", "oidcSub", "recipientId");
        assertThat(s.at("/$schema").asText()).isEqualTo("https://json-schema.org/draft/2020-12/schema");
    }

    private static void walk(JsonNode props, String path, List<String> bad) {
        props.fields().forEachRemaining(f -> {
            if (!f.getValue().hasNonNull("x-pii")) bad.add(path + f.getKey());
            JsonNode items = f.getValue().get("items");
            if (items != null && items.has("properties")) walk(items.get("properties"), path + f.getKey() + ".", bad);
        });
    }

    @Test
    void aRealEventValidatesAgainstTheSchemaAndTheWarehouseColumnsAreClassifiedToo() throws Exception {
        Object[] s = sentCampaign("\"carryAttributes\":true");
        String ann = (String) s[1];
        submitPersonal(ann, answers(personalForm(ann), "fine")).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated());
        submitOpen(campaign(CREATOR, null).get("shareToken").asText(), "anonymous");
        JsonSchema schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(ResponseContract.schemaJson());
        for (String payload : jdbc.queryForList("select payload from event_outbox", String.class)) {
            JsonNode data = json.readTree(payload).get("data");
            assertThat(schema.validate(data)).as(data.toString()).isEmpty();
        }
        // and a document that has an email in it is not a valid event of this contract only by convention: the never-present list says so
        assertThat(json.readTree(ResponseContract.schemaJson()).get("x-never-present").toString()).contains("email");
        assertThat(com.example.questionnaire.warehouse.WarehouseTables.ALL).allSatisfy(t -> assertThat(t.columns()).allSatisfy(c -> assertThat(c.pii()).isNotBlank()));
    }
}
