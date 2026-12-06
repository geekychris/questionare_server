package com.example.questionnaire.security;

import com.example.questionnaire.repository.LocalAccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Standalone: no OIDC_* settings at all; per-user local accounts. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {"app.oidc.issuer=", "app.oidc.backchannel-url=", "app.oidc.client-id=",
        "app.oidc.client-secret=", "app.local.admin-password=bootstrap-admin-pw"})  // ggignore: test-only placeholder credentials
class LocalLoginIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired LocalAccountService service;
    @Autowired LocalAccountRepository accounts;
    @Autowired LocalAccountBootstrap bootstrap;

    @BeforeEach
    void accounts() {
        accounts.deleteAll();
        bootstrap.bootstrap();
        service.create("carol", "carol's own password", List.of("creator"));
        service.create("rita", "rita's own password!", List.of("respondent"));
    }

    @Test
    void startsWithoutAnyProviderAndRedirectsBrowsersToTheLoginPage() throws Exception {
        mvc.perform(get("/")).andExpect(status().isFound()).andExpect(redirectedUrl("http://localhost/login"));
        mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/campaigns")).andExpect(status().isUnauthorized());
    }

    @Test
    void eachUserSignsInWithTheirOwnPasswordAndGetsTheirRoles() throws Exception {
        MockHttpSession admin = login("admin", "bootstrap-admin-pw");  // ggignore: test-only placeholder credentials
        mvc.perform(get("/api/me").session(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("admin")).andExpect(jsonPath("$.roles[0]").value("admin"));
        MockHttpSession carol = login("Carol", "carol's own password");
        mvc.perform(get("/api/me").session(carol)).andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("carol")).andExpect(jsonPath("$.roles[0]").value("creator"));
        // another user's password, or the admin's, does not open carol's account
        mvc.perform(formLogin().user("carol").password("rita's own password!")).andExpect(unauthenticated());  // ggignore: test-only placeholder credentials
        mvc.perform(formLogin().user("carol").password("bootstrap-admin-pw")).andExpect(unauthenticated());  // ggignore: test-only placeholder credentials
        mvc.perform(formLogin().user("nobody").password("whatever password")).andExpect(unauthenticated());  // ggignore: test-only placeholder credentials
    }

    @Test
    void adminManagesAccountsAndOthersCannot() throws Exception {
        MockHttpSession admin = login("admin", "bootstrap-admin-pw");  // ggignore: test-only placeholder credentials
        MockHttpSession carol = login("carol", "carol's own password");  // ggignore: test-only placeholder credentials
        mvc.perform(get("/api/local-accounts").session(carol)).andExpect(status().isForbidden());
        mvc.perform(get("/api/local-accounts").session(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].passwordHash").doesNotExist());
        mvc.perform(post("/api/local-accounts").session(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"dave\",\"password\":\"dave's own password\",\"roles\":[\"creator\"]}"))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/local-accounts").session(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"eve\",\"password\":\"short\",\"roles\":[\"creator\"]}"))
                .andExpect(status().isBadRequest());
        login("dave", "dave's own password");  // ggignore: test-only placeholder credentials
        String adminId = accounts.findByUsername("admin").orElseThrow().getId();
        mvc.perform(put("/api/local-accounts/" + adminId).session(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isConflict());
    }

    @Test
    void anyLocalUserCanChangeTheirOwnPassword() throws Exception {
        MockHttpSession rita = login("rita", "rita's own password!");  // ggignore: test-only placeholder credentials
        mvc.perform(post("/api/me/password").session(rita).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"nope nope nope\",\"newPassword\":\"rita's new password\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error", containsString("current password")));
        mvc.perform(post("/api/me/password").session(rita).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"rita's own password!\",\"newPassword\":\"rita's new password\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(formLogin().user("rita").password("rita's own password!")).andExpect(unauthenticated());  // ggignore: test-only placeholder credentials
        login("rita", "rita's new password");  // ggignore: test-only placeholder credentials
    }

    private MockHttpSession login(String user, String password) throws Exception {
        return (MockHttpSession) mvc.perform(formLogin().user(user).password(password))
                .andExpect(authenticated()).andReturn().getRequest().getSession();
    }
}
