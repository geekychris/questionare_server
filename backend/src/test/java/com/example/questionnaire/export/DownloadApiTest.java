package com.example.questionnaire.export;

import com.example.questionnaire.dto.CampaignDTO;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DownloadApiTest extends DownloadTestSupport {

    @Test
    void csvHasEverySubmissionAcrossCursorPagesWithTheFormulaGuardAndAnAttachmentName() throws Exception {
        CampaignDTO c = fiveResponses(); // page size is 2: three pages
        String body = mvc.perform(get("/api/campaigns/" + c.getId() + "/download?format=csv").with(ExportApiTest.OWNER_SESSION))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"campaign-" + c.getId() + "-wide.csv\""))
                .andExpect(header().string("Content-Type", org.hamcrest.Matchers.startsWith("text/csv")))
                .andReturn().getResponse().getContentAsString();
        List<List<String>> rows = ExportApiTest.csv(body);
        assertThat(rows).hasSize(6); // header + 5
        assertThat(rows.get(0).subList(0, 6)).containsExactly("submission_id", "campaign_id", "survey_id", "survey_version", "submitted_at", "respondent");
        assertThat(rows.get(0)).contains("colour", "tags", "score", "how_did_you_hear", "how_did_you_hear_other", "what_do_you_think_really");
        int said = rows.get(0).indexOf("what_do_you_think_really");
        assertThat(rows.stream().skip(1).map(r -> r.get(said))).containsExactly("Loved it, truly", "Meh", "'=HYPERLINK(\"http://evil\")", "ok", "bad");
        assertThat(rows.stream().skip(1).map(r -> r.get(0)).distinct()).hasSize(5);
    }

    @Test
    void longCsvHasOneRowPerAnswerRow() throws Exception {
        CampaignDTO c = fiveResponses();
        String body = mvc.perform(get("/api/campaigns/" + c.getId() + "/download?format=csv&shape=long").with(ExportApiTest.OWNER_SESSION))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<List<String>> rows = ExportApiTest.csv(body);
        assertThat(rows.get(0)).contains("question", "value");
        long expected = jdbc.queryForObject("select count(*) from user_responses", Long.class);
        assertThat(rows.size() - 1).isEqualTo((int) expected);
    }

    @Test
    void anAdminMayDownloadAndAnotherCreatorOrBadValuesGetTheSameAnswersAsTheFeed() throws Exception {
        CampaignDTO c = fiveResponses();
        mvc.perform(get("/api/campaigns/" + c.getId() + "/download").with(ExportApiTest.ADMIN_SESSION)).andExpect(status().isOk());
        mvc.perform(get("/api/campaigns/" + c.getId() + "/download").with(ExportApiTest.OTHER_SESSION)).andExpect(status().isNotFound());
        mvc.perform(get("/api/campaigns/" + c.getId() + "/download").with(ExportApiTest.as("pau_r", "respondent"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/campaigns/999999/download").with(ExportApiTest.OWNER_SESSION)).andExpect(status().isNotFound());
        mvc.perform(get("/api/campaigns/" + c.getId() + "/download?format=xlsx").with(ExportApiTest.OWNER_SESSION)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/campaigns/" + c.getId() + "/download?format=csv&shape=tall").with(ExportApiTest.OWNER_SESSION)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/campaigns/" + c.getId() + "/download")).andExpect(status().is4xxClientError());
    }
}
