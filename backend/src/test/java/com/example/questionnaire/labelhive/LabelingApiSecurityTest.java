package com.example.questionnaire.labelhive;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Only the campaign's owner or an admin; nobody else, and no respondent. */
class LabelingApiSecurityTest extends LabelingFlowBase {

    static final String BODY = "{\"questions\":[\"why\"],\"preset\":\"SENTIMENT\",\"judgmentsPerItem\":3}";

    @Test
    void ownerAndAdminCanCreatePullAndRead() throws Exception {
        long id = openCampaignWith("Great lunch");
        var created = body(mvc.perform(post("/api/campaigns/" + id + "/labeling-runs").with(CREATOR).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isOk()));
        long run = created.get(0).get("id").asLong();
        assertThat(created.get(0).get("state").asText()).isEqualTo("RUNNING");
        mvc.perform(get("/api/labeling-runs/" + run).with(CREATOR)).andExpect(status().isOk());
        mvc.perform(post("/api/labeling-runs/" + run + "/pull").with(CREATOR).with(csrf())).andExpect(status().isOk());
        mvc.perform(get("/api/labeling-runs/" + run).with(ADMIN)).andExpect(status().isOk());
        mvc.perform(post("/api/labeling-runs/" + run + "/pull").with(ADMIN).with(csrf())).andExpect(status().isOk());
        mvc.perform(post("/api/campaigns/" + id + "/labeling-runs").with(ADMIN).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isConflict());
        mvc.perform(post("/api/labeling-runs/" + run + "/push-new").with(ADMIN).with(csrf())).andExpect(status().isOk());
        mvc.perform(post("/api/labeling-runs/" + run + "/push-new").with(CREATOR).with(csrf())).andExpect(status().isOk());
    }

    @Test
    void anotherCreatorSeesNothingAndChangesNothing() throws Exception {
        long id = openCampaignWith("Great lunch");
        long run = labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0).getId();
        HIVE.requests.clear();
        mvc.perform(post("/api/campaigns/" + id + "/labeling-runs").with(OTHER).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isNotFound());
        mvc.perform(get("/api/campaigns/" + id + "/labeling-runs").with(OTHER)).andExpect(status().isNotFound());
        mvc.perform(get("/api/campaigns/" + id + "/labels").with(OTHER)).andExpect(status().isNotFound());
        mvc.perform(get("/api/labeling-runs/" + run).with(OTHER)).andExpect(status().isNotFound());
        mvc.perform(post("/api/labeling-runs/" + run + "/pull").with(OTHER).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(post("/api/labeling-runs/" + run + "/push-new").with(OTHER).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(post("/api/labeling-runs/" + run + "/retry").with(OTHER).with(csrf())).andExpect(status().isNotFound());
        assertThat(HIVE.requests).isEmpty();
        assertThat(runs.count()).isEqualTo(1);
    }

    @Test
    void anonymousAndRespondentCallersAreRefused() throws Exception {
        long id = openCampaignWith("Great lunch");
        long run = labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0).getId();
        var respondent = user("pau_resp", "rita", "respondent");
        mvc.perform(get("/api/labeling-runs/" + run)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/campaigns/" + id + "/labeling-runs").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/labeling-runs/" + run).with(respondent)).andExpect(status().isForbidden());
        mvc.perform(post("/api/labeling-runs/" + run + "/pull").with(respondent).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get("/api/campaigns/" + id + "/labels").with(respondent)).andExpect(status().isForbidden());
    }
}
