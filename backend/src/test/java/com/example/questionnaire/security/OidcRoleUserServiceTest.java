package com.example.questionnaire.security;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OidcRoleUserServiceTest {

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger signIn = (Logger) LoggerFactory.getLogger("com.example.questionnaire.signin");

    @BeforeEach
    void capture() {
        signIn.setLevel(Level.INFO);
        logs.start();
        signIn.addAppender(logs);
    }

    @AfterEach
    void release() {
        signIn.detachAppender(logs);
    }

    private static OidcUser userWith(Map<String, Object> extraClaims) {
        OidcIdToken.Builder b = OidcIdToken.withTokenValue("secret-token-value")
                .subject("sub_123").issuer("https://auth.example.test")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300))
                .claim("preferred_username", "alice");
        extraClaims.forEach(b::claim);
        return new DefaultOidcUser(List.of(new SimpleGrantedAuthority("OIDC_USER")), b.build(), "sub");
    }

    private static OidcUser load(String claim, Map<String, String> map, Map<String, Object> claims) {
        OidcUser fromDelegate = userWith(claims);
        return new OidcRoleUserService(req -> fromDelegate, claim, map).loadUser((OidcUserRequest) null);
    }

    @Test
    void replacesAuthoritiesWithMappedRolesAndUsesPreferredUsername() {
        OidcUser u = load("roles", Map.of(), Map.of("roles", List.of("creator")));
        assertThat(u.getAuthorities()).extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_CREATOR");
        assertThat(u.getName()).isEqualTo("alice");
        CurrentUser cu = CurrentUser.from(new org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken(
                u, u.getAuthorities(), "oidc"));
        assertThat(cu.id()).isEqualTo("sub_123");
        assertThat(cu.name()).isEqualTo("alice");
        assertThat(cu.roles()).containsExactly("creator");
    }

    @Test
    void usesTheConfiguredClaimAndMap() {
        assertThat(load("groups", Map.of("staff", "ADMIN"), Map.of("groups", List.of("staff"), "roles", List.of("creator")))
                .getAuthorities()).extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_ADMIN");
    }

    @Test
    void doesNotFallBackToAnotherClaim() {
        assertThatThrownBy(() -> load("roles", Map.of(), Map.of("groups", List.of("admin"))))
                .isInstanceOf(OAuth2AuthenticationException.class);
    }

    @Test
    void refusesLoginWithoutARoleAndLogsOneLineWithoutTheToken() {
        assertThatThrownBy(() -> load("roles", Map.of(), Map.of("roles", List.of("labeler"))))
                .isInstanceOf(OAuth2AuthenticationException.class)
                .satisfies(e -> assertThat(((OAuth2AuthenticationException) e).getError().getErrorCode())
                        .isEqualTo("access_denied"));
        assertThat(logs.list).hasSize(1);
        String line = logs.list.get(0).getFormattedMessage();
        assertThat(line).isEqualTo("sign-in refused sub=sub_123 username=alice reason=no_role");
        assertThat(line).doesNotContain("secret-token-value");
    }
}
