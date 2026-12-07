package com.example.questionnaire.events;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static org.assertj.core.api.Assertions.assertThat;

/** An event that cannot be built never costs the respondent their answer. */
class OutboxFailureTest extends EventsFlowBase {

    @MockitoSpyBean ResponseEventFactory factory;
    @Autowired OutboxService outbox;

    @Test
    void aBuildFailureIsCountedAndTheResponseIsStillStored() throws Exception {
        Mockito.doThrow(new IllegalStateException("cannot build")).when(factory).build(Mockito.any());
        String token = campaign(CREATOR, null).get("shareToken").asText();
        long before = outbox.buildFailures();
        submitOpen(token, "still stored");
        assertThat(jdbc.queryForObject("select count(*) from user_responses", Integer.class)).isGreaterThan(0);
        assertThat(jdbc.queryForObject("select count(*) from event_outbox", Integer.class)).isZero();
        assertThat(outbox.buildFailures()).isEqualTo(before + 1);
    }
}
