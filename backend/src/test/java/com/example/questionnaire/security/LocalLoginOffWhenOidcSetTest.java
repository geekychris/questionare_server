package com.example.questionnaire.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** With OIDC settings present and no LOCAL_LOGIN_ENABLED, local login does not exist. */
@SpringBootTest
@AutoConfigureMockMvc
class LocalLoginOffWhenOidcSetTest {

    @Autowired MockMvc mvc;
    @Autowired ApplicationContext ctx;

    @Test
    void entryPointIsTheProviderAndNoLocalLoginExists() throws Exception {
        mvc.perform(get("/")).andExpect(status().isFound())
                .andExpect(redirectedUrl("http://localhost/oauth2/authorization/oidc"));
        assertThatThrownBy(() -> ctx.getBean(LocalAccountService.class)).isInstanceOf(NoSuchBeanDefinitionException.class);
        assertThatThrownBy(() -> ctx.getBean(LocalAccountBootstrap.class)).isInstanceOf(NoSuchBeanDefinitionException.class);
        mvc.perform(get("/api/local-accounts")).andExpect(status().isUnauthorized());
    }

    @Test
    void anUnreachableProviderAnswers503NotAnError() throws Exception {
        // test application.yml points the backchannel at a host that does not resolve
        mvc.perform(get("/oauth2/authorization/oidc")).andExpect(status().isServiceUnavailable());
    }
}
