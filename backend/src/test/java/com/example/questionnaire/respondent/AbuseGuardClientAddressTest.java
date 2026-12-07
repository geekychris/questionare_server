package com.example.questionnaire.respondent;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;

class AbuseGuardClientAddressTest {

    private static MockHttpServletRequest request(String header, String value) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr("10.0.0.9");
        if (header != null) r.addHeader(header, value);
        return r;
    }

    @Test
    void usesTheSocketAddressWhenNoHeaderIsConfigured() {
        AbuseGuard g = new AbuseGuard(Clock.systemUTC(), "", 10, 60, 30);
        assertThat(g.client(request("X-Forwarded-For", "6.6.6.6"))).isEqualTo("10.0.0.9");
    }

    @Test
    void takesTheLastHopOfAForwardedList_notTheFirstWhichTheClientControls() {
        AbuseGuard g = new AbuseGuard(Clock.systemUTC(), "X-Forwarded-For", 10, 60, 30);
        assertThat(g.client(request("X-Forwarded-For", "6.6.6.6, 7.7.7.7, 203.0.113.5"))).isEqualTo("203.0.113.5");
        assertThat(g.client(request("X-Forwarded-For", "203.0.113.5"))).isEqualTo("203.0.113.5");
        assertThat(g.client(request(null, null))).isEqualTo("10.0.0.9");
    }
}
