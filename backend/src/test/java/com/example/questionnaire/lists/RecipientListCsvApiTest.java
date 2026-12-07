package com.example.questionnaire.lists;

import com.example.questionnaire.support.CampaignFlowBase;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** CSV import and export of recipient lists, attributes, editing, ownership. */
class RecipientListCsvApiTest extends CampaignFlowBase {

    static final String CSV = "name,email,company,role\r\n\"Doe, Jane\",jane@example.com,Acme,CTO\r\nSam,SAM@example.com,,\r\nJane again,Jane@example.com,Other,x\r\nBad,not-an-email,,\r\n";

    @Test
    void importCreatesAListWithAttributesDedupesAndReportsBadRows() throws Exception {
        JsonNode r = importList(CREATOR, "Customers", CSV);
        assertThat(r.get("imported").asInt()).isEqualTo(2);
        assertThat(r.get("duplicates").asInt()).isEqualTo(1);
        assertThat(r.get("errors")).hasSize(1);
        assertThat(r.get("errors").get(0).get("line").asInt()).isEqualTo(5);
        JsonNode members = r.get("list").get("members");
        assertThat(members.get(0).get("name").asText()).isEqualTo("Doe, Jane");
        assertThat(members.get(0).get("attributes").get("company").asText()).isEqualTo("Acme");
        assertThat(members.get(0).get("attributes").get("role").asText()).isEqualTo("CTO");
        assertThat(members.get(1).has("attributes")).isFalse();
    }

    @Test
    void multipartUploadWorksToo() throws Exception {
        var file = new MockMultipartFile("file", "people.csv", "text/csv", "email,segment\na@example.com,x\n".getBytes());
        JsonNode r = body(mvc.perform(multipart("/api/recipient-lists/import").file(file).param("name", "Uploaded").with(CREATOR).with(csrf()))
                .andExpect(status().isOk()));
        assertThat(r.get("list").get("members").get(0).get("attributes").get("segment").asText()).isEqualTo("x");
    }

    @Test
    void editingOneMemberKeepsTheOthersAndTheAttributes() throws Exception {
        JsonNode list = importList(CREATOR, "Customers", CSV).get("list");
        long id = list.get("id").asLong();
        String put = "{\"members\":[{\"email\":\"jane@example.com\",\"name\":\"Jane D.\",\"attributes\":{\"company\":\"Acme\",\"role\":\"CEO\"}},"
                + "{\"email\":\"sam@example.com\",\"name\":\"Sam\"},{\"email\":\"new@example.com\"}]}";
        JsonNode out = body(mvc.perform(put("/api/recipient-lists/" + id).with(CREATOR).with(csrf())
                .contentType("application/json").content(put)).andExpect(status().isOk()));
        assertThat(out.get("members")).hasSize(3);
        assertThat(out.get("members").get(0).get("attributes").get("role").asText()).isEqualTo("CEO");
        JsonNode again = body(mvc.perform(get("/api/recipient-lists/" + id).with(CREATOR)).andExpect(status().isOk()));
        assertThat(again.get("members").get(1).get("email").asText()).isEqualTo("sam@example.com");
        // a bad attribute name is a 400
        mvc.perform(put("/api/recipient-lists/" + id).with(CREATOR).with(csrf()).contentType("application/json")
                .content("{\"members\":[{\"email\":\"a@example.com\",\"attributes\":{\"bad key\":\"x\"}}]}")).andExpect(status().isBadRequest());
    }

    @Test
    void exportRoundTripsAndGuardsFormulaCells() throws Exception {
        JsonNode list = importList(CREATOR, "Customers", "name,email,note\n=HYPERLINK(\"http://x\"),a@example.com,@cmd\nOk,b@example.com,fine\n").get("list");
        long id = list.get("id").asLong();
        String csv = mvc.perform(get("/api/recipient-lists/" + id + "/export.csv").with(CREATOR)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(csv).startsWith("name,email,note\r\n").contains("'=HYPERLINK").contains("'@cmd").contains("Ok,b@example.com,fine");
        // the exported file imports again
        JsonNode again = importList(CREATOR, "Round trip", csv);
        assertThat(again.get("imported").asInt()).isEqualTo(2);
        assertThat(again.get("list").get("members").get(1).get("attributes").get("note").asText()).isEqualTo("fine");
    }

    @Test
    void otherCreatorsGet404AndTheLegacyPayloadStillWorks() throws Exception {
        long id = importList(CREATOR, "Mine", "email\na@example.com\n").get("list").get("id").asLong();
        mvc.perform(get("/api/recipient-lists/" + id + "/export.csv").with(OTHER)).andExpect(status().isNotFound());
        mvc.perform(get("/api/recipient-lists/" + id).with(OTHER)).andExpect(status().isNotFound());
        JsonNode legacy = body(mvc.perform(post("/api/recipient-lists").with(CREATOR).with(csrf()).contentType("application/json")
                .content("{\"name\":\"Old style\",\"members\":[\"Sam <sam@example.com>\",{\"email\":\"kim@example.com\",\"name\":\"Kim\"}]}"))
                .andExpect(status().isOk()));
        assertThat(legacy.get("members")).hasSize(2);
        assertThat(legacy.get("members").get(0).get("name").asText()).isEqualTo("Sam");
        assertThat(legacy.get("members").get(0).get("optedOut").asBoolean()).isFalse();
    }
}
