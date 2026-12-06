package com.example.questionnaire.security;

import com.example.questionnaire.model.LocalAccount;
import com.example.questionnaire.repository.LocalAccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@TestPropertySource(properties = {"app.oidc.issuer=", "app.local.admin-password=bootstrap-admin-pw"})  // ggignore: test-only placeholder credentials
class LocalAccountBootstrapTest {

    @Autowired LocalAccountRepository accounts;
    @Autowired LocalAccountService service;
    @Autowired PasswordEncoder encoder;
    @Autowired LocalAccountBootstrap bootstrap;

    @BeforeEach
    void clean() {
        accounts.deleteAll();
    }

    @Test
    void anEmptyTableGetsOneAdminFromTheConfiguredPassword() {
        assertThat(bootstrap.bootstrap()).isTrue();
        LocalAccount a = accounts.findAll().get(0);
        assertThat(accounts.count()).isEqualTo(1);
        assertThat(a.getUsername()).isEqualTo("admin");
        assertThat(a.roleList()).containsExactly("ADMIN");
        assertThat(encoder.matches("bootstrap-admin-pw", a.getPasswordHash())).isTrue();
    }

    @Test
    void runningTwiceOrWithAccountsPresentCreatesNothingMore() {
        assertThat(bootstrap.bootstrap()).isTrue();
        assertThat(bootstrap.bootstrap()).isFalse();
        assertThat(accounts.count()).isEqualTo(1);
        accounts.deleteAll();
        service.create("someone", "long enough password", List.of("creator"));
        assertThat(bootstrap.bootstrap()).isFalse();
        assertThat(accounts.count()).isEqualTo(1);
    }

    @Test
    void withoutAConfiguredPasswordItGeneratesARandomOneEachTime(@TempDir Path dir) throws Exception {
        LocalAccountBootstrap noPw1 = new LocalAccountBootstrap(accounts, service, "admin", "", "");
        assertThat(noPw1.bootstrap()).isTrue();
        String h1 = accounts.findAll().get(0).getPasswordHash();
        assertThat(encoder.matches("bootstrap-admin-pw", h1)).isFalse();
        accounts.deleteAll();
        new LocalAccountBootstrap(accounts, service, "admin", "", "").bootstrap();
        String h2 = accounts.findAll().get(0).getPasswordHash();
        assertThat(h2).isNotEqualTo(h1);

        accounts.deleteAll();
        Path f = dir.resolve("pw");
        Files.writeString(f, "password-from-file\n");
        new LocalAccountBootstrap(accounts, service, "root", "ignored-env-password", f.toString()).bootstrap();
        LocalAccount a = accounts.findAll().get(0);
        assertThat(a.getUsername()).isEqualTo("root");
        assertThat(encoder.matches("password-from-file", a.getPasswordHash())).isTrue();
    }

    @Test
    void accountsNeverShareACredential() {
        bootstrap.bootstrap();
        service.create("u1", "long enough password", List.of("creator"));
        service.create("u2", "long enough password", List.of("creator"));
        assertThat(accounts.findAll()).extracting(LocalAccount::getPasswordHash).doesNotHaveDuplicates();
    }
}
