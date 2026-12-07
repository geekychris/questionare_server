package com.example.questionnaire.respondent;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AbuseGuardClientAddressTest {

    private static MockHttpServletRequest request(String peer, String header, String value) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr(peer);
        if (header != null) r.addHeader(header, value);
        return r;
    }

    private static AbuseGuard guard(String header, String trusted) {
        return new AbuseGuard(Clock.systemUTC(), header, trusted, 10, 60, 30);
    }

    @Test
    void usesTheSocketAddressWhenNoHeaderIsConfigured() {
        assertThat(guard("", "10.0.0.0/8").client(request("10.0.0.9", "X-Forwarded-For", "6.6.6.6"))).isEqualTo("10.0.0.9");
    }

    @Test
    void anUntrustedPeersForwardedHeaderIsIgnored() {
        AbuseGuard g = guard("X-Forwarded-For", "10.0.0.0/8");
        assertThat(g.client(request("198.51.100.7", "X-Forwarded-For", "6.6.6.6"))).isEqualTo("198.51.100.7");
        assertThat(g.client(request("198.51.100.7", "X-Forwarded-For", "10.0.0.1"))).isEqualTo("198.51.100.7");
    }

    @Test
    void withNoTrustedProxiesTheHeaderIsNeverUsed() {
        assertThat(guard("X-Forwarded-For", "").client(request("10.0.0.9", "X-Forwarded-For", "6.6.6.6"))).isEqualTo("10.0.0.9");
        assertThat(guard("X-Forwarded-For", null).client(request("10.0.0.9", "X-Forwarded-For", "6.6.6.6"))).isEqualTo("10.0.0.9");
    }

    @Test
    void aTrustedPeerGivesTheRightmostHopThatIsNotItselfATrustedProxy() {
        AbuseGuard g = guard("X-Forwarded-For", "10.0.0.0/8, 192.0.2.1");
        // the client's own forged leading entries do not matter: the proxy appended the real peer last
        assertThat(g.client(request("10.0.0.9", "X-Forwarded-For", "6.6.6.6, 7.7.7.7, 203.0.113.5"))).isEqualTo("203.0.113.5");
        assertThat(g.client(request("10.0.0.9", "X-Forwarded-For", "203.0.113.5"))).isEqualTo("203.0.113.5");
        assertThat(g.client(request("10.0.0.9", "X-Forwarded-For", "6.6.6.6, 203.0.113.5, 10.1.2.3, 192.0.2.1"))).isEqualTo("203.0.113.5");
        assertThat(g.client(request("10.0.0.9", null, null))).isEqualTo("10.0.0.9");
        assertThat(g.client(request("10.0.0.9", "X-Forwarded-For", "10.4.4.4, 192.0.2.1"))).isEqualTo("10.0.0.9");
    }

    @Test
    void cidrMatchingCoversPrefixesSingleAddressesAndIpv6() {
        AbuseGuard g = guard("X-Real-IP", "172.16.0.0/12, 192.0.2.5, fd00::/8");
        assertThat(g.client(request("172.31.255.255", "X-Real-IP", "203.0.113.1"))).isEqualTo("203.0.113.1");
        assertThat(g.client(request("172.32.0.1", "X-Real-IP", "203.0.113.1"))).isEqualTo("172.32.0.1");
        assertThat(g.client(request("192.0.2.5", "X-Real-IP", "203.0.113.1"))).isEqualTo("203.0.113.1");
        assertThat(g.client(request("192.0.2.6", "X-Real-IP", "203.0.113.1"))).isEqualTo("192.0.2.6");
        assertThat(g.client(request("fd12::1", "X-Real-IP", "203.0.113.1"))).isEqualTo("203.0.113.1");
        assertThat(g.client(request("fe80::1", "X-Real-IP", "203.0.113.1"))).isEqualTo("fe80::1");
    }

    @Test
    void aMalformedHeaderFallsBackToThePeer() {
        AbuseGuard g = guard("X-Forwarded-For", "10.0.0.0/8");
        assertThat(g.client(request("10.0.0.9", "X-Forwarded-For", "not-an-address"))).isEqualTo("10.0.0.9");
        assertThat(g.client(request("10.0.0.9", "X-Forwarded-For", "6.6.6.6, evil.example.com"))).isEqualTo("10.0.0.9");
    }

    @Test
    void aBadTrustedProxyEntryFailsAtStartup() {
        assertThatThrownBy(() -> guard("X-Forwarded-For", "10.0.0.0/33")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> guard("X-Forwarded-For", "proxy.example.com")).isInstanceOf(IllegalArgumentException.class);
    }
}
