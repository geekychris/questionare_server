package com.example.questionnaire.export;

import com.example.questionnaire.support.CampaignFlowBase;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** attr_* columns, the pseudonymous respondent and data.attributes appear only when the campaign carries attributes. */
class ExportAttributesTest extends CampaignFlowBase {

    long answered(String extra) throws Exception {
        long list = importList(CREATOR, "People", "name,email,segment,company\nAnn,ann@example.com,beta,Acme\nBob,bob@example.com,,\n").get("list").get("id").asLong();
        JsonNode c = campaign(CREATOR, extra);
        long id = c.get("id").asLong();
        sync(CREATOR, id, list);
        send(CREATOR, id, "invite");
        drain();
        for (String who : new String[]{"ann@example.com", "bob@example.com"}) {
            String token = tokenSentTo(who);
            submitPersonal(token, answers(personalForm(token), "I like it, a lot")).andExpect(status().isCreated());
        }
        return id;
    }

    @Test
    void withCarryAttributesTheColumnsAreStableAndLabelHiveTasksHaveAttributes() throws Exception {
        long id = answered("\"carryAttributes\":true");
        String csv = mvc.perform(get("/api/campaigns/" + id + "/export").with(CREATOR)).andReturn().getResponse().getContentAsString();
        String[] lines = csv.split("\r\n");
        assertThat(lines[0]).startsWith("submission_id,campaign_id,survey_id,survey_version,submitted_at,respondent,")
                .endsWith(",attr_company,attr_segment");
        assertThat(lines[1] + lines[2]).contains("Acme,beta").contains("r-");
        JsonNode first = json.readTree(mvc.perform(get("/api/campaigns/" + id + "/export?format=jsonl").with(CREATOR)).andReturn()
                .getResponse().getContentAsString().split("\n")[0]);
        assertThat(first.get("attr_segment").asText()).isEqualTo("beta");
        String tasks = mvc.perform(get("/api/campaigns/" + id + "/export?format=labelhive").with(CREATOR)).andReturn().getResponse().getContentAsString();
        JsonNode task = json.readTree(tasks.split("\n")[0]);
        assertThat(task.get("data").get("attributes").get("company").asText()).isEqualTo("Acme");
        assertThat(task.get("data").get("submission_id").asText()).isNotBlank();
        // a person without attributes has no attributes object, not an empty one
        assertThat(json.readTree(tasks.split("\n")[1]).get("data").has("attributes")).isFalse();
        // the schema endpoint lists the columns campaigns of this survey add
        long survey = jdbc.queryForObject("select s.id from surveys s limit 1", Long.class);
        JsonNode schema = body(mvc.perform(get("/api/surveys/" + survey + "/schema").with(CREATOR)).andExpect(status().isOk()));
        assertThat(schema.get("extraColumns")).extracting(JsonNode::asText).containsExactly("attr_company", "attr_segment");
        assertThat(schema.get("jsonSchema").get("properties").has("attr_segment")).isTrue();
    }

    @Test
    void withoutItNoAttributeColumnsAndTheRespondentIsStillPseudonymous() throws Exception {
        long id = answered(null);
        String csv = mvc.perform(get("/api/campaigns/" + id + "/export").with(CREATOR)).andReturn().getResponse().getContentAsString();
        assertThat(csv.split("\r\n")[0]).doesNotContain("attr_").doesNotContain("edited_at");
        assertThat(csv).contains(",r-").doesNotContain("beta").doesNotContain("Acme");
        long survey = jdbc.queryForObject("select s.id from surveys s limit 1", Long.class);
        JsonNode schema = body(mvc.perform(get("/api/surveys/" + survey + "/schema").with(CREATOR)).andExpect(status().isOk()));
        assertThat(schema.get("extraColumns")).isEmpty();
    }
}
