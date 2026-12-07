package com.example.questionnaire.warehouse;

import com.example.questionnaire.events.EventsFlowBase;
import com.example.questionnaire.warehouse.WarehouseTables.Table;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

class DimensionSyncTest extends EventsFlowBase {

    @Autowired DimensionSync dims;

    @Test
    void recipientsAreAPseudonymStatusAndAttributesNeverAnEmailOrName() throws Exception {
        sentCampaign("\"carryAttributes\":true");
        InMemoryLake lake = new InMemoryLake();
        dims.sync(lake);
        Map<String, Map<String, Object>> rows = lake.dims.get("recipients");
        assertThat(rows).hasSize(2);
        for (Map<String, Object> r : rows.values()) {
            assertThat(r.keySet()).containsExactlyInAnyOrderElementsOf(WarehouseTables.RECIPIENTS.columns().stream().map(WarehouseTables.Column::name).toList());
            assertThat(String.valueOf(r.get("recipient_pseudonym"))).matches("p-[0-9a-f]{32}");
            assertThat(r.toString()).doesNotContain("@example.com").doesNotContain("Ann").doesNotContain("Bob").doesNotContain("Example");
            assertThat(r.get("status")).isEqualTo("INVITED");
            assertThat(String.valueOf(r.get("attributes"))).contains("segment");
        }
    }

    @Test
    void attributesAreNotWrittenForACampaignThatDoesNotCarryThem() throws Exception {
        sentCampaign(null);
        InMemoryLake lake = new InMemoryLake();
        dims.sync(lake);
        assertThat(lake.dims.get("recipients").values()).allSatisfy(r -> assertThat((Map<?, ?>) r.get("attributes")).isEmpty());
    }

    @Test
    void unchangedRowsAreNotRewrittenAndARenamedCampaignIs() throws Exception {
        Object[] s = sentCampaign(null);
        InMemoryLake lake = new InMemoryLake();
        assertThat(dims.sync(lake)).isGreaterThan(0);
        assertThat(lake.dims.keySet()).containsExactlyInAnyOrder("surveys", "questions", "campaigns", "recipients");
        int writes = lake.writes;
        assertThat(dims.sync(lake)).isZero();
        assertThat(lake.writes).isEqualTo(writes);

        mvc.perform(put("/api/campaigns/" + s[0]).with(CREATOR).with(csrf()).contentType("application/json")
                .content("{\"name\":\"Renamed campaign\"}")).andReturn();
        assertThat(dims.sync(lake)).isEqualTo(1);
        assertThat(lake.dims.get("campaigns").get(String.valueOf(s[0])).get("name")).isEqualTo("Renamed campaign");
    }

    @Test
    void questionsHaveOneRowPerQuestionPerVersion() throws Exception {
        sentCampaign(null);
        InMemoryLake lake = new InMemoryLake();
        dims.sync(lake);
        Table q = WarehouseTables.QUESTIONS;
        assertThat(lake.dims.get(q.name()).values()).extracting(r -> r.get("machine_name")).containsExactlyInAnyOrder("pizza", "why");
        assertThat(List.of(lake.dims.get(q.name()).values().iterator().next().get("survey_version"))).containsExactly(1);
    }
}
