package com.example.questionnaire.respondent;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.questionnaire.support.CampaignFlowBase;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Recipient data is owner-only; exports and webhooks never carry it; raw tokens never reach a log. */
class RecipientPrivacyTest extends CampaignFlowBase {

    @DynamicPropertySource
    static void webhooks(DynamicPropertyRegistry r) {
        r.add("app.webhooks.allowed-hosts", () -> "127.0.0.1");
        r.add("app.webhooks.secret", () -> "privacy-test-secret");
    }

    @Test
    void nonOwnersAndAnonymousCannotReadRecipientData() throws Exception {
        long list = importList(CREATOR, "People", "name,email\nAnn,ann@example.com\n").get("list").get("id").asLong();
        long c = campaign(CREATOR, null).get("id").asLong();
        sync(CREATOR, c, list);
        send(CREATOR, c, "invite");
        drain();

        for (String path : new String[]{"/recipients", "/deliveries", "/tracking"}) {
            mvc.perform(get("/api/campaigns/" + c + path).with(OTHER)).andExpect(status().isNotFound());
            mvc.perform(get("/api/campaigns/" + c + path)).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/campaigns/" + c + path).with(CREATOR)).andExpect(status().isOk());
            mvc.perform(get("/api/campaigns/" + c + path).with(ADMIN)).andExpect(status().isOk());
        }
        mvc.perform(post("/api/campaigns/" + c + "/links").with(OTHER).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(post("/api/campaigns/" + c + "/links").with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/campaigns/" + c + "/send").with(OTHER).with(csrf()).contentType("application/json")
                .content("{\"kind\":\"invite\"}")).andExpect(status().isNotFound());
        mvc.perform(post("/api/campaigns/" + c + "/recipients/sync").with(OTHER).with(csrf()).contentType("application/json")
                .content("{\"listIds\":[" + list + "]}")).andExpect(status().isNotFound());
        // and a creator cannot sync somebody else's list into their own campaign
        long mine = campaign(OTHER, "\"name\":\"mine\"").get("id").asLong();
        mvc.perform(post("/api/campaigns/" + mine + "/recipients/sync").with(OTHER).with(csrf()).contentType("application/json")
                .content("{\"listIds\":[" + list + "]}")).andExpect(status().isNotFound());
    }

    @Test
    void exportsAndWebhookPayloadsNeverContainEmailOrName() throws Exception {
        long list = importList(CREATOR, "People", "name,email,team\nAnnabel Example,annabel@example.com,red\n").get("list").get("id").asLong();
        long c = campaign(CREATOR, "\"carryAttributes\":true,\"webhookUrl\":\"http://127.0.0.1:9/hook\"").get("id").asLong();
        sync(CREATOR, c, list);
        send(CREATOR, c, "invite");
        drain();
        String token = tokenSentTo("annabel@example.com");
        submitPersonal(token, answers(personalForm(token), "thanks")).andExpect(status().isCreated());

        for (String q : new String[]{"?format=csv", "?format=csv&shape=long", "?format=jsonl", "?format=labelhive"}) {
            String out = mvc.perform(get("/api/campaigns/" + c + "/export" + q).with(CREATOR)).andReturn().getResponse().getContentAsString();
            assertThat(out).as(q).doesNotContain("annabel").doesNotContain("Annabel").doesNotContain("@example.com");
            if (!q.contains("labelhive")) assertThat(out).as(q).contains("r-");
        }
        var payloads = jdbc.queryForList("select payload from webhook_deliveries", String.class);
        assertThat(payloads).isNotEmpty();
        assertThat(String.join("\n", payloads)).doesNotContain("annabel").doesNotContain("Annabel").doesNotContain("@example.com");
        assertThat(jdbc.queryForObject("select count(*) from user_responses where user_id like '%@%'", Long.class)).isZero();
    }

    @Test
    void rawTokensNeverReachTheLogs() throws Exception {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        Level before = root.getLevel();
        root.setLevel(Level.INFO); // production levels for frameworks; com.example logs at DEBUG as configured for tests
        root.addAppender(appender);
        try {
            long list = importList(CREATOR, "People", "name,email\nAnn,ann@example.com\n").get("list").get("id").asLong();
            long c = campaign(CREATOR, null).get("id").asLong();
            sync(CREATOR, c, list);
            send(CREATOR, c, "invite");
            drain();
            String survey = tokenSentTo("ann@example.com");
            String unsub = unsubTokenSentTo("ann@example.com");
            JsonNode form = personalForm(survey);
            saveDraft(survey, "{\"answers\":[]}");
            submitPersonal(survey, answers(form, "x")).andExpect(status().isCreated());
            mvc.perform(get("/r/k/" + survey)).andReturn();
            mvc.perform(get("/r/u/" + unsub)).andReturn();
            mvc.perform(post("/r/u/" + unsub)).andReturn();
            mvc.perform(post("/api/campaigns/" + c + "/links").with(CREATOR).with(csrf())).andExpect(status().isOk());
            mvc.perform(get("/r/k/" + "Z".repeat(22))).andReturn();

            assertThat(appender.list.stream().filter(e -> e.getLoggerName().startsWith("com.example"))).isNotEmpty();
            for (ILoggingEvent e : appender.list) {
                if (!e.getLoggerName().startsWith("com.example")) continue;
                String line = e.getFormattedMessage();
                assertThat(line).as(line).doesNotContain(survey).doesNotContain(unsub).doesNotContain("Z".repeat(22));
            }
        } finally {
            root.detachAppender(appender);
            root.setLevel(before);
        }
    }
}
