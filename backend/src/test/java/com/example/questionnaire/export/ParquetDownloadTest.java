package com.example.questionnaire.export;

import com.example.questionnaire.dto.CampaignDTO;
import com.example.questionnaire.warehouse.WarehouseTables;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.parquet.example.data.Group;
import org.apache.parquet.hadoop.ParquetFileReader;
import org.apache.parquet.ParquetReadOptions;
import org.apache.parquet.io.LocalInputFile;
import org.apache.parquet.schema.MessageType;
import org.apache.parquet.schema.PrimitiveType.PrimitiveTypeName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static com.example.questionnaire.support.TestData.OWNER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ParquetDownloadTest extends DownloadTestSupport {

    record Parquet(MessageType schema, List<Group> rows) { }

    Parquet read(byte[] bytes) throws Exception {
        java.nio.file.Path tmp = Files.createTempFile("download", ".parquet");
        try {
            Files.write(tmp, bytes);
            LocalInputFile in = new LocalInputFile(tmp);
            MessageType schema;
            List<Group> rows = new ArrayList<>();
            try (ParquetFileReader r = ParquetFileReader.open(in, ParquetReadOptions.builder(new org.apache.parquet.conf.PlainParquetConfiguration()).build())) {
                schema = r.getFooter().getFileMetaData().getSchema();
                org.apache.parquet.io.MessageColumnIO io = new org.apache.parquet.io.ColumnIOFactory().getColumnIO(schema);
                org.apache.parquet.column.page.PageReadStore pages;
                while ((pages = r.readNextRowGroup()) != null) {
                    org.apache.parquet.io.RecordReader<Group> rr = io.getRecordReader(pages, new org.apache.parquet.example.data.simple.convert.GroupRecordConverter(schema));
                    for (long i = 0; i < pages.getRowCount(); i++) {
                        rows.add(rr.read());
                    }
                }
            }
            return new Parquet(schema, rows);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    byte[] download(CampaignDTO c, String query) throws Exception {
        return mvc.perform(get("/api/campaigns/" + c.getId() + "/download?format=parquet" + query).with(ExportApiTest.OWNER_SESSION))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment; filename=\"campaign-" + c.getId())))
                .andReturn().getResponse().getContentAsByteArray();
    }

    @Test
    void wideParquetIsAValidFileWithTypedColumnsAndOneRowPerSubmission() throws Exception {
        CampaignDTO c = fiveResponses();
        byte[] bytes = download(c, "");
        assertThat(new String(bytes, 0, 4, StandardCharsets.US_ASCII)).isEqualTo("PAR1");
        assertThat(new String(bytes, bytes.length - 4, 4, StandardCharsets.US_ASCII)).isEqualTo("PAR1");
        Parquet p = read(bytes);
        assertThat(p.rows()).hasSize(5);
        assertThat(p.schema().getType("score").asPrimitiveType().getPrimitiveTypeName()).isEqualTo(PrimitiveTypeName.INT64);
        assertThat(p.schema().getType("survey_version").asPrimitiveType().getPrimitiveTypeName()).isEqualTo(PrimitiveTypeName.INT32);
        assertThat(p.schema().getType("colour").asPrimitiveType().getPrimitiveTypeName()).isEqualTo(PrimitiveTypeName.BINARY);
        List<Long> scores = p.rows().stream().map(g -> g.getLong("score", 0)).toList();
        assertThat(scores).containsExactly(4L, 2L, 5L, 3L, 1L);
        assertThat(p.rows().get(0).getString("colour", 0)).isEqualTo("blue");
        assertThat(p.rows().get(0).getString("tags", 0)).isEqualTo("[\"fast\",\"nice\"]");
        assertThat(p.rows().get(0).getString("what_do_you_think_really", 0)).isEqualTo("Loved it, truly");
        assertThat(p.rows().get(4).getFieldRepetitionCount("tags")).isZero(); // unanswered is null
    }

    @Test
    void aColumnAddedByVersionTwoIsNullForVersionOneRows() throws Exception {
        CampaignDTO c = fiveResponses();
        long survey = c.getSurveyId();
        JsonNode doc = json.readTree(mvc.perform(post("/api/surveys/" + survey + "/versions").with(ExportApiTest.OWNER_SESSION).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        ((ArrayNode) doc.get("sections").get(0).get("questions")).add(((ObjectNode) json.createObjectNode())
                .put("qid", "vegan").put("type", "YES_NO").put("text", "Vegan?").put("required", false));
        mvc.perform(put("/api/surveys/" + survey + "/draft").with(ExportApiTest.OWNER_SESSION).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(doc))).andExpect(status().isOk());
        mvc.perform(post("/api/surveys/" + survey + "/publish").with(ExportApiTest.OWNER_SESSION).with(csrf())).andExpect(status().isOk());

        Parquet p = read(download(c, ""));
        assertThat(p.rows()).hasSize(5);
        assertThat(p.schema().containsField("vegan")).isTrue();
        assertThat(p.rows()).allSatisfy(g -> assertThat(g.getFieldRepetitionCount("vegan")).isZero());
        assertThat(OWNER).isNotNull();
    }

    @Test
    void longParquetHasTheWarehouseAnswersColumns() throws Exception {
        CampaignDTO c = fiveResponses();
        Parquet p = read(download(c, "&shape=long"));
        assertThat(p.schema().getFields().stream().map(f -> f.getName()).toList())
                .containsExactlyElementsOf(WarehouseTables.ANSWERS.columns().stream().map(WarehouseTables.Column::name).toList());
        long rows = jdbc.queryForObject("select count(*) from user_responses", Long.class);
        // "other" free text becomes its own row, the same as in the warehouse
        assertThat(p.rows().size()).isGreaterThanOrEqualTo((int) rows);
        Group score = p.rows().stream().filter(g -> g.getString("question", 0).equals("score")).findFirst().orElseThrow();
        assertThat(score.getDouble("value_number", 0)).isEqualTo(4.0);
        assertThat(score.getString("value", 0)).isEqualTo("4");
        Group tag = p.rows().stream().filter(g -> g.getString("question", 0).equals("tags")).findFirst().orElseThrow();
        assertThat(tag.getString("value_choice", 0)).isEqualTo("fast");
        assertThat(tag.getFieldRepetitionCount("value_number")).isZero();
    }
}
