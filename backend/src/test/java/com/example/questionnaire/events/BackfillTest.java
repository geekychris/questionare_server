package com.example.questionnaire.events;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class BackfillTest extends EventsFlowBase {

    @Test
    void backfillCreatesEventsOnlyForSubmissionsWithoutOneAndIsIdempotent() throws Exception {
        String token = campaign(CREATOR, null).get("shareToken").asText();
        submitOpen(token, "one");
        submitOpen(token, "two");
        List<String> original = jdbc.queryForList("select event_id from event_outbox order by seq", String.class);
        assertThat(original).hasSize(2);
        // a response from before events existed: drop its event
        jdbc.update("delete from event_outbox where seq = (select min(seq) from event_outbox)");

        mvc.perform(post("/api/admin/events/backfill").with(ADMIN).with(csrf())).andExpect(status().isOk()).andExpect(jsonPath("$.created").value(1));
        assertThat(jdbc.queryForList("select event_id from event_outbox", String.class)).containsExactlyInAnyOrderElementsOf(original);
        mvc.perform(post("/api/admin/events/backfill").with(ADMIN).with(csrf())).andExpect(status().isOk()).andExpect(jsonPath("$.created").value(0));
        assertThat(jdbc.queryForObject("select count(*) from event_outbox", Integer.class)).isEqualTo(2);
    }

    @Test
    void adminEndpointsNeedTheAdminRole() throws Exception {
        mvc.perform(post("/api/admin/events/backfill").with(CREATOR).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/events/requeue").with(CREATOR).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/events/status").with(CREATOR)).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/contract/publish").with(CREATOR).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/events/status").with(ADMIN)).andExpect(status().isOk()).andExpect(jsonPath("$.pending").value(0));
    }
}
