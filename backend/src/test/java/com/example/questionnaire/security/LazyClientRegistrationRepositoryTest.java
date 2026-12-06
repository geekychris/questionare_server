package com.example.questionnaire.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LazyClientRegistrationRepositoryTest {

    private static final String ISSUER = "https://auth.example.test";
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicInteger fetches = new AtomicInteger();
    private final AtomicLong now = new AtomicLong(1_000);
    private final java.util.List<String> urls = new java.util.ArrayList<>();
    private volatile boolean down;

    private OidcSettings settings(String backchannel, String scopes) {
        return new OidcSettings(ISSUER, backchannel, "client-1", "secret-1", null, scopes, null, null);
    }

    private LazyClientRegistrationRepository repo(OidcSettings s) {
        return new LazyClientRegistrationRepository(s, url -> {
            fetches.incrementAndGet();
            urls.add(url);
            if (down) {
                throw new IOException("connection refused");
            }
            return json.readTree(StubProvider.document(ISSUER));
        }, now::get);
    }

    @Test
    void startsWithoutContactingTheProviderAndFetchesOnFirstUse() {
        LazyClientRegistrationRepository r = repo(settings(null, null));
        assertThat(fetches).hasValue(0);
        ClientRegistration reg = r.findByRegistrationId("oidc");
        assertThat(fetches).hasValue(1);
        assertThat(urls).containsExactly(ISSUER + "/.well-known/openid-configuration");
        assertThat(reg.getClientId()).isEqualTo("client-1");
        assertThat(reg.getAuthorizationGrantType()).isEqualTo(AuthorizationGrantType.AUTHORIZATION_CODE);
        assertThat(reg.getScopes()).containsExactlyInAnyOrder("openid", "profile", "email");
        assertThat(reg.getRedirectUri()).isEqualTo("{baseUrl}/login/oauth2/code/{registrationId}");
        assertThat(reg.getProviderDetails().getAuthorizationUri()).isEqualTo(ISSUER + "/oidc/authorize");
        assertThat(reg.getProviderDetails().getConfigurationMetadata()).containsEntry("end_session_endpoint", ISSUER + "/oidc/end_session");
    }

    @Test
    void usesTheConfiguredScopes() {
        assertThat(repo(settings(null, "openid groups")).findByRegistrationId("oidc").getScopes())
                .containsExactlyInAnyOrder("openid", "groups");
    }

    @Test
    void successIsCachedAndOtherIdsAreUnknown() {
        LazyClientRegistrationRepository r = repo(settings(null, null));
        assertThat(r.findByRegistrationId("oidc")).isSameAs(r.findByRegistrationId("oidc"));
        assertThat(fetches).hasValue(1);
        assertThat(r.findByRegistrationId("other")).isNull();
        assertThat(fetches).hasValue(1);
    }

    @Test
    void failureIsReportedAndRetriedOnlyAfterTheThrottle() {
        LazyClientRegistrationRepository r = repo(settings(null, null));
        down = true;
        assertThatThrownBy(() -> r.findByRegistrationId("oidc"))
                .isInstanceOf(LazyClientRegistrationRepository.UnavailableException.class)
                .hasMessageContaining("unavailable");
        now.addAndGet(1_000);
        assertThatThrownBy(() -> r.findByRegistrationId("oidc"))
                .isInstanceOf(LazyClientRegistrationRepository.UnavailableException.class);
        assertThat(fetches).as("throttled: no second fetch yet").hasValue(1);

        down = false;
        now.addAndGet(LazyClientRegistrationRepository.RETRY_MILLIS);
        assertThat(r.findByRegistrationId("oidc")).isNotNull();
        assertThat(fetches).hasValue(2);
    }

    @Test
    void tokenAndJwksGoToTheBackchannelButAuthorizeStaysBrowserFacing() {
        ClientRegistration reg = repo(settings("http://auth.internal:8443", null)).findByRegistrationId("oidc");
        assertThat(urls).containsExactly("http://auth.internal:8443/.well-known/openid-configuration");
        assertThat(reg.getProviderDetails().getTokenUri()).isEqualTo("http://auth.internal:8443/oidc/token");
        assertThat(reg.getProviderDetails().getJwkSetUri()).isEqualTo("http://auth.internal:8443/oidc/keys");
        assertThat(reg.getProviderDetails().getUserInfoEndpoint().getUri()).isEqualTo("http://auth.internal:8443/oidc/userinfo");
        assertThat(reg.getProviderDetails().getAuthorizationUri()).isEqualTo(ISSUER + "/oidc/authorize");
        assertThat(reg.getProviderDetails().getIssuerUri()).isEqualTo(ISSUER);
    }

    @Test
    void aDocumentForAnotherIssuerIsRejected() {
        LazyClientRegistrationRepository r = new LazyClientRegistrationRepository(settings(null, null),
                url -> json.readTree(StubProvider.document("https://evil.example")), now::get);
        assertThatThrownBy(() -> r.findByRegistrationId("oidc")).hasMessageContaining("does not match");
    }

    @Test
    void aDocumentWithoutEndpointsIsRejected() {
        LazyClientRegistrationRepository r = new LazyClientRegistrationRepository(settings(null, null),
                url -> json.readTree("{\"issuer\":\"" + ISSUER + "\"}"), now::get);
        assertThatThrownBy(() -> r.findByRegistrationId("oidc")).hasMessageContaining("authorization_endpoint");
    }

    @Test
    void theRealHttpFetcherReadsADiscoveryDocument() {
        StubProvider stub = StubProvider.get();
        int before = stub.hits.get();
        ClientRegistration reg = new LazyClientRegistrationRepository(settings(stub.url(), null)).findByRegistrationId("oidc");
        assertThat(stub.hits.get()).isEqualTo(before + 1);
        assertThat(reg.getProviderDetails().getTokenUri()).isEqualTo(stub.url() + "/oidc/token");
    }
}
