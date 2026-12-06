package com.example.questionnaire.security;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.questionnaire.model.UserProfile;
import com.example.questionnaire.repository.LocalAccountRepository;
import com.example.questionnaire.repository.UserProfileRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.event.InteractiveAuthenticationSuccessEvent;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;

/** I1 (profile on first sign-in) and I3 (every sign-in logged), both methods. Local mode on, OIDC settings present. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {"app.auth.local-login=true", "app.local.admin-password=bootstrap-admin-pw"})  // ggignore: test-only placeholder credentials
class SignInProfileTest {

    @Autowired UserProfileRepository profiles;
    @Autowired LocalAccountRepository accounts;
    @Autowired LocalAccountBootstrap bootstrap;
    @Autowired ApplicationEventPublisher events;
    @Autowired MockMvc mvc;

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger signIn = (Logger) LoggerFactory.getLogger("com.example.questionnaire.signin");

    @BeforeEach
    void setUp() {
        profiles.deleteAll();
        accounts.deleteAll();
        bootstrap.bootstrap();
        signIn.setLevel(Level.INFO);
        logs.start();
        signIn.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        signIn.detachAppender(logs);
    }

    private void oidcSignIn(String sub, String name, String email) {
        OidcIdToken.Builder t = OidcIdToken.withTokenValue("super-secret-id-token").subject(sub)
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).claim("preferred_username", name);
        if (email != null) {
            t.claim("email", email);
        }
        DefaultOidcUser u = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_CREATOR")), t.build(), "sub");
        events.publishEvent(new InteractiveAuthenticationSuccessEvent(
                new OAuth2AuthenticationToken(u, u.getAuthorities(), "oidc"), getClass()));
    }

    @Test
    void firstOidcSignInCreatesTheProfileAndLaterOnesRefreshIt() {
        oidcSignIn("sub-1", "alice", "alice@example.com");
        UserProfile first = profiles.findById("sub-1").orElseThrow();
        assertThat(first.getPreferredUsername()).isEqualTo("alice");
        assertThat(first.getEmail()).isEqualTo("alice@example.com");

        oidcSignIn("sub-1", "alice2", "alice2@example.com");
        assertThat(profiles.count()).isEqualTo(1);
        UserProfile second = profiles.findById("sub-1").orElseThrow();
        assertThat(second.getPreferredUsername()).isEqualTo("alice2");
        assertThat(second.getCreatedAt()).isEqualTo(first.getCreatedAt());
        assertThat(second.getLastLoginAt()).isAfterOrEqualTo(first.getLastLoginAt());
    }

    @Test
    void aLocalSignInCreatesALocalProfile() throws Exception {
        mvc.perform(formLogin().user("admin").password("bootstrap-admin-pw"));  // ggignore: test-only placeholder credentials
        String id = accounts.findByUsername("admin").orElseThrow().getId();
        UserProfile p = profiles.findById("local:" + id).orElseThrow();
        assertThat(p.getPreferredUsername()).isEqualTo("admin");
        assertThat(p.getEmail()).isNull();
    }

    @Test
    void everyOutcomeIsLoggedOnceWithoutSecrets() throws Exception {
        oidcSignIn("sub-9", "ivy", null);
        mvc.perform(formLogin().user("admin").password("bootstrap-admin-pw"));  // ggignore: test-only placeholder credentials
        mvc.perform(formLogin().user("admin").password("a wrong password!!"));  // ggignore: test-only placeholder credentials
        mvc.perform(formLogin().user("ghost").password("a wrong password!!"));  // ggignore: test-only placeholder credentials
        try {
            new OidcRoleUserService(r -> new DefaultOidcUser(List.of(), OidcIdToken.withTokenValue("super-secret-id-token")
                .subject("sub-x").issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60))
                .claim("preferred_username", "norole").build(), "sub"), "roles", java.util.Map.of())
                    .loadUser(null);
        } catch (org.springframework.security.oauth2.core.OAuth2AuthenticationException expected) {
            // refused, as intended
        }

        List<String> lines = logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        String adminSub = "local:" + accounts.findByUsername("admin").orElseThrow().getId();
        assertThat(lines).containsExactly(
                "sign-in ok sub=sub-9 username=ivy method=oidc",
                "sign-in ok sub=" + adminSub + " username=admin method=local",
                "sign-in failed method=local username=admin reason=bad_credentials",
                "sign-in failed method=local username=ghost reason=bad_credentials",
                "sign-in refused sub=sub-x username=norole reason=no_role");
        assertThat(String.join("\n", lines)).doesNotContain("super-secret-id-token", "bootstrap-admin-pw", "wrong password");
        assertThat(profiles.findById("sub-x")).as("a refused identity gets no profile").isEmpty();
        assertThat(profiles.findById("local:ghost")).isEmpty();
    }
}
