package com.example.questionnaire.respondent;

import com.example.questionnaire.support.CampaignFlowBase;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The anonymous open link: switch, per-address limits, bot check; plus the token-guessing limit on personal links. */
class OpenLinkAbuseTest extends CampaignFlowBase {

    @DynamicPropertySource
    static void limits(DynamicPropertyRegistry r) {
        r.add("app.respondent.bot-check", () -> true);
        r.add("app.respondent.min-fill-seconds", () -> 1);
        r.add("app.respondent.submits-per-hour", () -> 10);
        r.add("app.respondent.loads-per-minute", () -> 60);
        r.add("app.respondent.guesses-per-minute", () -> 30);
        r.add("app.respondent.client-ip-header", () -> "X-Forwarded-For");
        r.add("app.respondent.trusted-proxies", () -> "10.200.0.0/16");
    }

    static RequestPostProcessor from(String ip) {
        return r -> {
            r.setRemoteAddr(ip);
            return r;
        };
    }

    /** A request from {@code peer} that also claims, in X-Forwarded-For, to come from {@code claimed}. */
    static RequestPostProcessor via(String peer, String claimed) {
        return r -> {
            r.setRemoteAddr(peer);
            r.addHeader("X-Forwarded-For", claimed);
            return r;
        };
    }

    ResultActions submit(String token, String ip, JsonNode form, String stamp, String website) throws Exception {
        String base = answers(form, "hello");
        String body = base.substring(0, base.length() - 1) + (stamp == null ? "" : ",\"stamp\":\"" + stamp + "\"")
                + (website == null ? "" : ",\"website\":\"" + website + "\"") + "}";
        return mvc.perform(post("/r/" + token + "/responses").with(from(ip)).header("X-Respondent", "1")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    JsonNode form(String token, String ip) throws Exception {
        return body(mvc.perform(get("/r/" + token + "/form").with(from(ip))).andExpect(status().isOk()));
    }

    @Test
    void aSwitchedOffOpenLinkAnswersAsIfUnknownButPersonalLinksStillWork() throws Exception {
        JsonNode c = campaign(CREATOR, "\"openLinkEnabled\":false");
        String token = c.get("shareToken").asText();
        mvc.perform(get("/r/" + token).with(from("10.1.0.1"))).andExpect(status().isNotFound());
        mvc.perform(get("/r/" + token + "/form").with(from("10.1.0.1"))).andExpect(status().isNotFound());
        mvc.perform(post("/r/" + token + "/responses").with(from("10.1.0.1")).header("X-Respondent", "1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"answers\":[]}")).andExpect(status().isNotFound());

        long list = importList(CREATOR, "People", "name,email\nAnn,ann@example.com\n").get("list").get("id").asLong();
        sync(CREATOR, c.get("id").asLong(), list);
        send(CREATOR, c.get("id").asLong(), "invite");
        drain();
        mvc.perform(get("/r/k/" + tokenSentTo("ann@example.com") + "/form").with(from("10.1.0.1"))).andExpect(status().isOk());
    }

    @Test
    void theEleventhSubmitInAnHourFromOneAddressIs429WithRetryAfterAndAnotherAddressIsUnaffected() throws Exception {
        String token = campaign(CREATOR, null).get("shareToken").asText();
        JsonNode form = form(token, "10.2.0.1");
        String[] stamps = new String[12];
        for (int i = 0; i < stamps.length; i++) stamps[i] = form(token, "10.2.0." + (10 + i)).get("stamp").asText();
        Thread.sleep(1100); // the stamps must be older than min-fill-seconds
        for (int i = 0; i < 10; i++) {
            submit(token, "10.2.0.1", form, stamps[i], "").andExpect(status().isCreated());
        }
        submit(token, "10.2.0.1", form, stamps[10], "").andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
        submit(token, "10.2.0.2", form, stamps[10], "").andExpect(status().isCreated());
    }

    @Test
    void aStampIsSingleUseOverHttp() throws Exception {
        String token = campaign(CREATOR, null).get("shareToken").asText();
        JsonNode form = form(token, "10.2.1.1");
        String stamp = form.get("stamp").asText();
        Thread.sleep(1100);
        submit(token, "10.2.1.1", form, stamp, "").andExpect(status().isCreated());
        submit(token, "10.2.1.1", form, stamp, "").andExpect(status().isBadRequest());
        submit(token, "10.2.1.2", form, stamp, "").andExpect(status().isBadRequest());
    }

    @Test
    void aSpoofedForwardedForFromAnUntrustedPeerDoesNotBypassTheLimits() throws Exception {
        String token = campaign(CREATOR, null).get("shareToken").asText();
        JsonNode form = form(token, "10.2.2.1");
        String[] stamps = new String[12];
        for (int i = 0; i < stamps.length; i++) stamps[i] = form(token, "10.2.2.1").get("stamp").asText();
        Thread.sleep(1100);
        for (int i = 0; i < 10; i++) {
            mvc.perform(post("/r/" + token + "/responses").with(via("10.2.2.1", "192.0.2." + i)).header("X-Respondent", "1")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(answers(form, "x").replaceFirst("}$", ",\"stamp\":\"" + stamps[i] + "\"}"))).andExpect(status().isCreated());
        }
        for (int i = 10; i < 12; i++) {
            mvc.perform(post("/r/" + token + "/responses").with(via("10.2.2.1", "192.0.2." + (100 + i))).header("X-Respondent", "1")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(answers(form, "x").replaceFirst("}$", ",\"stamp\":\"" + stamps[i] + "\"}"))).andExpect(status().isTooManyRequests());
        }
        // token guessing: a new claimed address per guess is still one client
        for (int i = 0; i < 30; i++) {
            mvc.perform(get("/r/k/" + String.format("%022d", i) + "/form").with(via("10.4.9.1", "198.51.100." + i))).andExpect(status().isNotFound());
        }
        mvc.perform(get("/r/k/" + "9".repeat(22) + "/form").with(via("10.4.9.1", "198.51.100.200"))).andExpect(status().isTooManyRequests());
    }

    @Test
    void behindATrustedProxyEachForwardedClientHasItsOwnBudget() throws Exception {
        for (int i = 0; i < 30; i++) {
            mvc.perform(get("/r/k/" + String.format("%022d", i) + "/form").with(via("10.200.0.1", "203.0.113.1"))).andExpect(status().isNotFound());
        }
        mvc.perform(get("/r/k/" + "9".repeat(22) + "/form").with(via("10.200.0.1", "203.0.113.1"))).andExpect(status().isTooManyRequests());
        // a forged leading entry does not help, and another real client is unaffected
        mvc.perform(get("/r/k/" + "9".repeat(22) + "/form").with(via("10.200.0.1", "1.1.1.1, 203.0.113.1"))).andExpect(status().isTooManyRequests());
        mvc.perform(get("/r/k/" + "9".repeat(22) + "/form").with(via("10.200.0.1", "203.0.113.2"))).andExpect(status().isNotFound());
    }

    @Test
    void tooFastMissingForgedOrTrappedSubmitsAre400WithTheSameMessage() throws Exception {
        String token = campaign(CREATOR, null).get("shareToken").asText();
        String ip = "10.3.0.1";
        JsonNode form = form(token, ip);
        String stamp = form.get("stamp").asText();
        // faster than the minimum fill time
        String tooFast = submit(token, ip, form, stamp, "").andExpect(status().isBadRequest()).andReturn().getResponse().getErrorMessage();
        Thread.sleep(1100);
        String missing = submit(token, ip, form, null, "").andExpect(status().isBadRequest()).andReturn().getResponse().getErrorMessage();
        String forged = submit(token, ip, form, "1.AAAA", "").andExpect(status().isBadRequest()).andReturn().getResponse().getErrorMessage();
        String forgedAge = submit(token, ip, form, "1000." + stamp.substring(stamp.indexOf('.') + 1), "").andExpect(status().isBadRequest()).andReturn().getResponse().getErrorMessage();
        String trapped = submit(token, ip, form, stamp, "http://spam.example").andExpect(status().isBadRequest()).andReturn().getResponse().getErrorMessage();
        for (String r : new String[]{missing, forged, forgedAge, trapped}) {
            assertThat(r).isNotBlank().isEqualTo(tooFast);
        }
        // a stamp of another campaign does not work here
        String other = campaign(CREATOR, "\"name\":\"other\"").get("shareToken").asText();
        String otherStamp = form(other, ip).get("stamp").asText();
        submit(token, ip, form, otherStamp, "").andExpect(status().isBadRequest());
        // and the good one still does, once
        submit(token, ip, form, stamp, "").andExpect(status().isCreated());
        submit(token, ip, form, stamp, "").andExpect(status().isBadRequest());
    }

    @Test
    void guessingPersonalAndUnsubscribeTokensIsLimitedPerAddress() throws Exception {
        for (int i = 0; i < 30; i++) {
            mvc.perform(get("/r/k/" + String.format("%022d", i) + "/form").with(from("10.4.0.1"))).andExpect(status().isNotFound());
        }
        mvc.perform(get("/r/k/" + "9".repeat(22) + "/form").with(from("10.4.0.1"))).andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
        mvc.perform(post("/r/u/" + "9".repeat(22)).with(from("10.4.0.1"))).andExpect(status().isTooManyRequests());
        mvc.perform(get("/r/k/" + "9".repeat(22) + "/form").with(from("10.4.0.2"))).andExpect(status().isNotFound());
        mvc.perform(get("/r/k/" + "9".repeat(22)).with(from("10.4.0.1"))).andExpect(status().isTooManyRequests())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string(containsString("Too many requests")));
    }

    @Test
    void pageAndFormLoadsAreRateLimited() throws Exception {
        String token = campaign(CREATOR, null).get("shareToken").asText();
        for (int i = 0; i < 60; i++) {
            mvc.perform(get("/r/" + token + "/form").with(from("10.5.0.1"))).andExpect(status().isOk());
        }
        mvc.perform(get("/r/" + token + "/form").with(from("10.5.0.1"))).andExpect(status().isTooManyRequests());
        mvc.perform(get("/r/" + token + "/form").with(from("10.5.0.2"))).andExpect(status().isOk());
    }
}
