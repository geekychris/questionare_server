package com.example.questionnaire.support;

import com.example.questionnaire.mail.DeliveryWorker;
import com.example.questionnaire.mail.FakeSmtpServer;
import com.example.questionnaire.mail.ReminderScheduler;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.IOException;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Shared set-up for the SURVEY-3 flow tests: a fake SMTP server (never a real provider), a signed-in
 * creator and admin, and helpers that drive the author API (import list, create campaign, sync, send)
 * and read personal links out of the captured mail. The delivery worker's timer is off in tests;
 * {@link #drain()} runs one pass.
 */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class CampaignFlowBase {

    public static final FakeSmtpServer SMTP;

    static {
        try {
            SMTP = new FakeSmtpServer();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void mail(DynamicPropertyRegistry r) {
        r.add("app.mail.host", () -> "127.0.0.1");
        r.add("app.mail.port", SMTP::port);
        r.add("app.mail.tls", () -> "none");
        r.add("app.mail.from", () -> "surveys@example.com");
        r.add("app.mail.rate-per-hour", () -> 100000);
        r.add("app.mail.rate-per-recipient-per-hour", () -> 1000);
    }

    @AfterAll
    static void stopSmtp() {
        SMTP.clear();
    }

    public static final Pattern PERSONAL = Pattern.compile("/r/k/([A-Za-z0-9_-]{22})");
    public static final Pattern UNSUB = Pattern.compile("/r/u/([A-Za-z0-9_-]{22})");

    @Autowired
    protected MockMvc mvc;
    @Autowired
    protected ObjectMapper json;
    @Autowired
    protected JdbcTemplate jdbc;
    @Autowired
    protected DeliveryWorker worker;
    @Autowired
    protected ReminderScheduler reminders;

    protected ApiHelper api;

    public static RequestPostProcessor user(String sub, String name, String... roles) {
        List<GrantedAuthority> authorities = Arrays.stream(roles)
                .map(r -> (GrantedAuthority) new SimpleGrantedAuthority("ROLE_" + r.toUpperCase())).toList();
        return oidcLogin().authorities(authorities)
                .idToken(t -> t.subject(sub).claim("preferred_username", name).claim("roles", List.of(roles)));
    }

    public static final RequestPostProcessor CREATOR = user("pau_owner", "olga", "creator");
    public static final RequestPostProcessor OTHER = user("pau_other", "otto", "creator");
    public static final RequestPostProcessor ADMIN = user("pau_admin", "chris", "admin");

    /** Runs before the tables are emptied (the schema-upgrade scenarios look at pre-existing rows here). */
    protected void beforeClean() {
    }

    @BeforeEach
    void cleanAll() {
        beforeClean();
        TestData.clean(jdbc);
        jdbc.update("delete from recipient_list_entries");
        jdbc.update("delete from recipient_lists");
        SMTP.clear();
        worker.resetThrottle();
        api = new ApiHelper(mvc, json);
    }

    protected JsonNode body(org.springframework.test.web.servlet.ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString());
    }

    /** Imports a CSV as a new list; returns the response ({list, imported, duplicates, errors}). */
    protected JsonNode importList(RequestPostProcessor who, String name, String csv) throws Exception {
        return body(mvc.perform(post("/api/recipient-lists/import").param("name", name).with(who).with(csrf())
                .contentType("text/csv").content(csv)).andExpect(status().isOk()));
    }

    /** A lunch survey campaign for {@code who}; {@code extra} is more JSON members or null. */
    protected JsonNode campaign(RequestPostProcessor who, String extra) throws Exception {
        return api.lunchCampaign(who, extra);
    }

    /** Same, posted without the test default of an open link, so the real defaults apply. */
    protected JsonNode campaignWithDefaults(RequestPostProcessor who) throws Exception {
        return api.campaignAsPosted(who, api.publishedSurvey(who, ApiHelper.LUNCH), null);
    }

    protected JsonNode sync(RequestPostProcessor who, long campaignId, long... listIds) throws Exception {
        String ids = String.join(",", Arrays.stream(listIds).mapToObj(String::valueOf).toList());
        return body(mvc.perform(post("/api/campaigns/" + campaignId + "/recipients/sync").with(who).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"listIds\":[" + ids + "]}")).andExpect(status().isOk()));
    }

    protected void send(RequestPostProcessor who, long campaignId, String kind) throws Exception {
        mvc.perform(post("/api/campaigns/" + campaignId + "/send").with(who).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"" + kind + "\"}")).andExpect(status().isAccepted());
    }

    /** One pass of the delivery worker. */
    protected int drain() {
        return worker.tick(Clock.systemDefaultZone());
    }

    /** The personal-link token in the first message sent to {@code to}. */
    protected String tokenSentTo(String to) {
        for (int i = SMTP.messages().size() - 1; i >= 0; i--) {
            var m = SMTP.messages().get(i);
            if (m.to().stream().anyMatch(t -> t.toLowerCase().contains(to.toLowerCase()))) {
                Matcher x = PERSONAL.matcher(m.data());
                if (x.find()) return x.group(1);
            }
        }
        throw new AssertionError("no personal link mailed to " + to);
    }

    protected String unsubTokenSentTo(String to) {
        for (var m : SMTP.messages()) {
            if (m.to().stream().anyMatch(t -> t.toLowerCase().contains(to.toLowerCase()))) {
                Matcher x = UNSUB.matcher(m.data());
                if (x.find()) return x.group(1);
            }
        }
        throw new AssertionError("no unsubscribe link mailed to " + to);
    }

    /** Answers for the lunch survey from a personal-link form. */
    protected String answers(JsonNode form, String text) {
        return api.lunchAnswers(form, text);
    }

    protected JsonNode personalForm(String token) throws Exception {
        return body(mvc.perform(get("/r/k/" + token + "/form")).andExpect(status().isOk()));
    }

    protected org.springframework.test.web.servlet.ResultActions submitPersonal(String token, String body) throws Exception {
        return mvc.perform(post("/r/k/" + token + "/responses").header("X-Respondent", "1")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    protected org.springframework.test.web.servlet.ResultActions saveDraft(String token, String body) throws Exception {
        return mvc.perform(put("/r/k/" + token + "/draft").header("X-Respondent", "1")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
