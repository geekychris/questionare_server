package com.example.questionnaire.labelhive;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LabelingDuplicateRunTest extends LabelingFlowBase {

    @Test
    void secondRunForSameQuestionIs409WithExistingId() throws Exception {
        long id = openCampaignWith("Great lunch", "Too cold");
        LabelingRun first = labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);
        int jobs = HIVE.jobs.size();

        for (LabelPreset p : List.of(LabelPreset.SENTIMENT, LabelPreset.SUMMARY)) {
            assertThatThrownBy(() -> labeling.create(id, request(p, "why"), OWNER_USER))
                    .isInstanceOfSatisfying(DuplicateRunException.class, e -> {
                        assertThat(e.getStatusCode().value()).isEqualTo(409);
                        assertThat(e.getExistingRunId()).isEqualTo(first.getId());
                    });
        }
        // also when the first run failed
        jdbc.update("update labeling_runs set state = 'FAILED' where id = ?", first.getId());
        assertThatThrownBy(() -> labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER)).isInstanceOf(DuplicateRunException.class);
        assertThat(runs.findByCampaignIdOrderByIdDesc(id)).hasSize(1);
        assertThat(HIVE.jobs).hasSize(jobs);
    }

    @Test
    void duplicateIsA409WithJsonBodyOverHttp() throws Exception {
        long id = openCampaignWith("Great lunch");
        LabelingRun first = labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/campaigns/" + id + "/labeling-runs").with(CREATOR)
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType("application/json").content("{\"questions\":[\"why\"],\"preset\":\"SENTIMENT\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.existingRunId").value(first.getId()));
    }

    @Test
    void otherCampaignIsAllowed() throws Exception {
        long one = openCampaignWith("Great lunch");
        long two = openCampaignWith("Too cold");
        labeling.create(one, request(LabelPreset.SENTIMENT, "why"), OWNER_USER);
        assertThat(labeling.create(two, request(LabelPreset.SENTIMENT, "why"), OWNER_USER)).hasSize(1);
    }
}
