package com.example.questionnaire.security;

import com.example.questionnaire.model.LocalAccount;
import com.example.questionnaire.repository.LocalAccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@TestPropertySource(properties = {"app.oidc.issuer=", "app.local.admin-password=bootstrap-admin-pw"})  // ggignore: test-only placeholder credentials
class LocalAccountServiceTest {

    @Autowired LocalAccountService service;
    @Autowired LocalAccountRepository accounts;
    @Autowired PasswordEncoder encoder;

    @BeforeEach
    void clean() {
        accounts.deleteAll();
    }

    @Test
    void storesABcryptHashNotThePassword() {
        LocalAccount a = service.create("Alice", "correct horse battery", List.of("creator"));
        assertThat(a.getUsername()).isEqualTo("alice");
        assertThat(a.getPasswordHash()).startsWith("$2").doesNotContain("correct horse");
        assertThat(encoder.matches("correct horse battery", a.getPasswordHash())).isTrue();
    }

    @Test
    void usernamesAreUniqueIgnoringCase() {
        service.create("alice", "correct horse battery", List.of("creator"));
        assertThatThrownBy(() -> service.create("ALICE", "another long password", List.of("creator")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("exists");
    }

    @Test
    void rejectsWeakPasswordsBadUsernamesAndUnknownRoles() {
        assertThatThrownBy(() -> service.create("bob", "short", List.of("creator"))).hasMessageContaining("12");
        assertThatThrownBy(() -> service.create("bobbobbobbobbob", "bobbobbobbobbob", List.of("creator"))).hasMessageContaining("username");
        assertThatThrownBy(() -> service.create("bad name", "long enough password", List.of("creator"))).hasMessageContaining("username");
        assertThatThrownBy(() -> service.create("bob", "long enough password", List.of("boss"))).hasMessageContaining("role");
        assertThatThrownBy(() -> service.create("bob", "long enough password", List.of())).hasMessageContaining("role");
    }

    @Test
    void theLastEnabledAdminCannotBeDisabledOrDemoted() {
        LocalAccount a = service.create("root", "long enough password", List.of("admin"));
        assertThatThrownBy(() -> service.update(a.getId(), null, false)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.update(a.getId(), List.of("creator"), null)).isInstanceOf(IllegalStateException.class);

        LocalAccount b = service.create("root2", "long enough password", List.of("admin"));
        service.update(a.getId(), List.of("creator"), null);
        assertThat(accounts.findById(a.getId()).orElseThrow().roleList()).containsExactly("CREATOR");
        assertThatThrownBy(() -> service.update(b.getId(), null, false)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void changingAPasswordNeedsTheCurrentOne() {
        LocalAccount a = service.create("carol", "long enough password", List.of("creator"));
        assertThatThrownBy(() -> service.changePassword(a.getId(), "wrong password!!", "a brand new password"))
                .hasMessageContaining("current password");
        service.changePassword(a.getId(), "long enough password", "a brand new password");
        assertThat(encoder.matches("a brand new password", accounts.findById(a.getId()).orElseThrow().getPasswordHash())).isTrue();
    }
}
