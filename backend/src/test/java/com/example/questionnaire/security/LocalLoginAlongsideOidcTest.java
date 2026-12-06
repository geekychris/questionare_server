package com.example.questionnaire.security;

import com.example.questionnaire.repository.LocalAccountRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** OIDC settings present and LOCAL_LOGIN_ENABLED=true: both sign-in methods work. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {"app.auth.local-login=true", "app.local.admin-password=bootstrap-admin-pw"})  // ggignore: test-only placeholder credentials
class LocalLoginAlongsideOidcTest {

    @DynamicPropertySource
    static void provider(DynamicPropertyRegistry registry) {
        registry.add("app.oidc.backchannel-url", () -> StubProvider.get().url());
    }

    @Autowired MockMvc mvc;
    @Autowired LocalAccountRepository accounts;

    @Test
    void bothWorkAndTheEntryPointIsTheLoginPage() throws Exception {
        mvc.perform(get("/")).andExpect(status().isFound()).andExpect(redirectedUrl("http://localhost/login"));
        assertThat(accounts.findByUsername("admin")).isPresent();
        mvc.perform(formLogin().user("admin").password("bootstrap-admin-pw")).andExpect(authenticated());  // ggignore: test-only placeholder credentials
        mvc.perform(get("/oauth2/authorization/oidc")).andExpect(status().isFound());
    }
}
