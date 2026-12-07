package com.example.questionnaire.mail;

import com.example.questionnaire.support.CampaignFlowBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The outbox worker against a fake clock and a scripted MailService. */
class DeliveryWorkerTest extends CampaignFlowBase {

    @MockitoBean
    MailService mail;

    @DynamicPropertySource
    static void throttle(DynamicPropertyRegistry r) {
        r.add("app.mail.throttle-per-minute", () -> 3);
    }

    /** Set once the rows are queued, so they are due at t0. */
    Instant t0 = Instant.now();

    Clock at(Duration after) {
        return Clock.fixed(t0.plus(after), ZoneId.systemDefault());
    }

    @BeforeEach
    void reset() {
        Mockito.reset(mail);
        worker.resetThrottle();
    }

    long queue(int people) throws Exception {
        StringBuilder csv = new StringBuilder("name,email\n");
        for (int i = 0; i < people; i++) csv.append("P").append(i).append(",p").append(i).append("@example.com\n");
        long list = importList(CREATOR, "People", csv.toString()).get("list").get("id").asLong();
        long c = campaign(CREATOR, null).get("id").asLong();
        sync(CREATOR, c, list);
        send(CREATOR, c, "invite");
        t0 = Instant.now().plusSeconds(1);
        return c;
    }

    List<Map<String, Object>> rows() {
        return jdbc.queryForList("select status, attempts, last_error, next_attempt_at from mail_deliveries order by id");
    }

    @Test
    void sendsAtMostThePerMinuteThrottle() throws Exception {
        queue(5);
        assertThat(worker.tick(at(Duration.ZERO))).isEqualTo(3);
        verify(mail, times(3)).send(anyString(), anyString(), anyString(), anyMap());
        assertThat(worker.tick(at(Duration.ofSeconds(30)))).isZero(); // same minute: nothing more
        assertThat(worker.tick(at(Duration.ofSeconds(61)))).isEqualTo(2);
        verify(mail, times(5)).send(anyString(), anyString(), anyString(), anyMap());
        assertThat(rows()).allMatch(r -> r.get("status").equals("SENT"));
        assertThat(jdbc.queryForObject("select invites_sent from campaigns", Integer.class)).isEqualTo(5);
    }

    @Test
    void transientFailuresRetryAt1m5m30mThenFail() throws Exception {
        queue(1);
        doThrow(new MailException(MailException.Kind.FAILED, "the email didn't go out: connection refused"))
                .when(mail).send(anyString(), anyString(), anyString(), anyMap());
        assertThat(worker.tick(at(Duration.ZERO))).isEqualTo(1);
        assertThat(rows().get(0)).containsEntry("status", "QUEUED").containsEntry("attempts", 1);
        assertThat(worker.tick(at(Duration.ofSeconds(59)))).isZero();            // not due before 1 minute
        assertThat(worker.tick(at(Duration.ofSeconds(61)))).isEqualTo(1);
        assertThat(rows().get(0)).containsEntry("attempts", 2);
        assertThat(worker.tick(at(Duration.ofMinutes(5)))).isZero();              // second retry waits 5 minutes from t+61s
        assertThat(worker.tick(at(Duration.ofSeconds(61).plusMinutes(5).plusSeconds(1)))).isEqualTo(1);
        assertThat(rows().get(0)).containsEntry("attempts", 3).containsEntry("status", "QUEUED");
        assertThat(worker.tick(at(Duration.ofMinutes(10)))).isZero();             // third waits 30 minutes
        assertThat(worker.tick(at(Duration.ofSeconds(61).plusMinutes(5).plusSeconds(1).plusMinutes(30).plusSeconds(1)))).isEqualTo(1);
        assertThat(rows().get(0)).containsEntry("attempts", 4).containsEntry("status", "FAILED");
        assertThat(worker.tick(at(Duration.ofHours(5)))).isZero();                // nothing left to do
        verify(mail, times(4)).send(anyString(), anyString(), anyString(), anyMap());
    }

    @Test
    void anInvalidAddressFailsOnceAndMarksTheRecipientBounced() throws Exception {
        queue(1);
        doThrow(new MailException(MailException.Kind.INVALID, "that isn't a plain email address"))
                .when(mail).send(anyString(), anyString(), anyString(), anyMap());
        worker.tick(at(Duration.ZERO));
        assertThat(rows().get(0)).containsEntry("status", "FAILED").containsEntry("attempts", 1);
        assertThat(worker.tick(at(Duration.ofHours(1)))).isZero();
        assertThat(jdbc.queryForObject("select status from campaign_recipients", String.class)).isEqualTo("BOUNCED");
    }

    @Test
    void aPermanentSmtpRejectionIsNotRetried() throws Exception {
        queue(1);
        doThrow(new MailException(MailException.Kind.FAILED, "the email didn't go out: 550 5.1.1 user unknown"))
                .when(mail).send(anyString(), anyString(), anyString(), anyMap());
        worker.tick(at(Duration.ZERO));
        assertThat(rows().get(0)).containsEntry("status", "FAILED").containsEntry("attempts", 1);
        assertThat(jdbc.queryForObject("select status from campaign_recipients", String.class)).isEqualTo("BOUNCED");
    }

    @Test
    void aRateLimitAnswerRequeuesWithoutSpendingAnAttempt() throws Exception {
        queue(1);
        doThrow(new MailException(MailException.Kind.RATE_LIMITED, "too many emails sent in the last hour"))
                .doNothing().when(mail).send(anyString(), anyString(), anyString(), anyMap());
        worker.tick(at(Duration.ZERO));
        assertThat(rows().get(0)).containsEntry("status", "QUEUED").containsEntry("attempts", 0);
        worker.tick(at(Duration.ofSeconds(61)));
        assertThat(rows().get(0)).containsEntry("status", "SENT").containsEntry("attempts", 1);
    }

    @Test
    void aCampaignClosedMeanwhileSkipsTheRow() throws Exception {
        long c = queue(2);
        jdbc.update("update campaigns set active = false where id = ?", c);
        assertThat(worker.tick(at(Duration.ZERO))).isEqualTo(2);
        verify(mail, never()).send(anyString(), anyString(), anyString(), anyMap());
        assertThat(rows()).allMatch(r -> r.get("status").equals("SKIPPED") && "campaign closed".equals(r.get("last_error")));
    }

    @Test
    void theDeliveryLogShowsStatusAndASanitisedErrorOnly() throws Exception {
        long c = queue(1);
        doThrow(new MailException(MailException.Kind.FAILED, "boom\r\nBcc: x@evil.org https://survey.example.test/r/k/" + "A".repeat(22)))
                .when(mail).send(any(), any(), any(), any());
        worker.tick(at(Duration.ZERO));
        String err = jdbc.queryForObject("select last_error from mail_deliveries", String.class);
        assertThat(err).doesNotContain("\n").doesNotContain("\r").doesNotContain("A".repeat(22));
        mvc.perform(get("/api/campaigns/" + c + "/deliveries").with(CREATOR)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("QUEUED")).andExpect(jsonPath("$[0].attempts").value(1))
                .andExpect(jsonPath("$[0].to").value("p0@example.com"))
                .andExpect(jsonPath("$[0].link").doesNotExist()).andExpect(jsonPath("$[0].token").doesNotExist());
    }

    @Test
    void theMessageHasAPersonalLinkAnUnsubscribeLinkAndHeaders() throws Exception {
        queue(1);
        worker.tick(at(Duration.ZERO));
        var subject = org.mockito.ArgumentCaptor.forClass(String.class);
        var text = org.mockito.ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        var headers = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(mail).send(anyString(), subject.capture(), text.capture(), headers.capture());
        assertThat(text.getValue()).containsPattern("https://survey\\.example\\.test/r/k/[A-Za-z0-9_-]{22}")
                .containsPattern("https://survey\\.example\\.test/r/u/[A-Za-z0-9_-]{22}").contains("Hi P0,");
        assertThat(headers.getValue()).containsKeys("List-Unsubscribe", "List-Unsubscribe-Post");
        assertThat(subject.getValue()).startsWith("You're invited");
        // only hashes are stored
        assertThat(jdbc.queryForList("select token_hash from recipient_tokens", String.class)).hasSize(2)
                .allMatch(h -> h.matches("[0-9a-f]{64}"));
    }
}
