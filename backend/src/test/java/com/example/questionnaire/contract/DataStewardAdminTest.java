package com.example.questionnaire.contract;

import com.example.questionnaire.events.EventsFlowBase;
import org.junit.jupiter.api.Test;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DataStewardAdminTest extends EventsFlowBase {

    @Test
    void publishingWithoutConfigurationIsAConflictAndTheContractIsReadable() throws Exception {
        mvc.perform(post("/api/admin/contract/publish").with(ADMIN).with(csrf())).andExpect(status().isConflict());
        mvc.perform(get("/api/admin/contract").with(ADMIN)).andExpect(status().isOk())
                .andExpect(jsonPath("$.properties.respondentId.x-pii").value("pseudonymous-identifier"));
    }
}
