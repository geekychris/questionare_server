package com.example.questionnaire.mail;

import com.example.questionnaire.support.CampaignFlowBase;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ReminderSchedulerTest extends CampaignFlowBase {

    final Instant now = Instant.now();

    Clock at(Duration after) {
        return Clock.fixed(now.plus(after), ZoneId.systemDefault());
    }

    /** Four people invited 4 days ago; Cat answered, Dan opted out afterwards. Reminders at +3 and +7 days. */
    long setup(String extra) throws Exception {
        long list = importList(CREATOR, "People", "name,email\nAnn,ann@example.com\nBob,bob@example.com\nCat,cat@example.com\nDan,dan@example.com\n")
                .get("list").get("id").asLong();
        long c = campaign(CREATOR, "\"reminderDays\":[3,7]" + (extra == null ? "" : "," + extra)).get("id").asLong();
        sync(CREATOR, c, list);
        send(CREATOR, c, "invite");
        drain();
        jdbc.update("update campaign_recipients set invited_at = ?", LocalDateTime.now().minusDays(4));
        String cat = tokenSentTo("cat@example.com");
        submitPersonal(cat, answers(personalForm(cat), "x")).andExpect(status().isCreated());
        mvc.perform(post("/r/u/" + unsubTokenSentTo("dan@example.com"))).andExpect(status().isOk());
        SMTP.clear();
        return c;
    }

    @Test
    void remindsOnlyInvitedOrStartedNonResponders() throws Exception {
        setup(null);
        assertThat(reminders.tick(at(Duration.ZERO))).isEqualTo(2);
        assertThat(jdbc.queryForList("select to_email from mail_deliveries where kind='REMINDER' order by to_email", String.class))
                .containsExactly("ann@example.com", "bob@example.com");
        drain();
        assertThat(SMTP.messages()).hasSize(2);
        assertThat(SMTP.messages().get(0).data()).contains("Subject: Reminder:").containsPattern("/r/k/[A-Za-z0-9_-]{22}");
    }

    @Test
    void notTwiceForTheSameOffsetAndTheSecondOffsetIsHonoured() throws Exception {
        setup(null);
        assertThat(reminders.tick(at(Duration.ZERO))).isEqualTo(2);
        assertThat(reminders.tick(at(Duration.ZERO))).isZero();
        assertThat(reminders.tick(at(Duration.ofHours(23)))).isZero();             // day 7 not reached (invited 4 days ago)
        assertThat(reminders.tick(at(Duration.ofDays(3).plusHours(1)))).isEqualTo(2); // 7+ days after the invite
        assertThat(reminders.tick(at(Duration.ofDays(30)))).isZero();              // both offsets used up
        assertThat(jdbc.queryForObject("select count(*) from mail_deliveries where kind='REMINDER'", Long.class)).isEqualTo(4L);
        assertThat(jdbc.queryForList("select reminder_count from campaign_recipients where email='ann@example.com'", Integer.class)).containsExactly(2);
    }

    @Test
    void nothingIsSentBeforeTheFirstOffsetOrAfterClose() throws Exception {
        long c = setup(null);
        jdbc.update("update campaign_recipients set invited_at = ?", LocalDateTime.now().minusDays(1));
        assertThat(reminders.tick(at(Duration.ZERO))).isZero();
        jdbc.update("update campaign_recipients set invited_at = ?", LocalDateTime.now().minusDays(4));
        mvc.perform(post("/api/campaigns/" + c + "/share/close").with(CREATOR).with(csrf())).andExpect(status().isOk());
        assertThat(reminders.tick(at(Duration.ZERO))).isZero();
        assertThat(jdbc.queryForObject("select count(*) from mail_deliveries where kind='REMINDER'", Long.class)).isZero();
    }

    @Test
    void reminderDaysAreValidated() throws Exception {
        long c = campaign(CREATOR, null).get("id").asLong();
        for (String bad : new String[]{"[0]", "[61]", "[1,2,3,4,5,6]", "[-1]"}) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/campaigns/" + c + "/messages")
                    .with(CREATOR).with(csrf()).contentType("application/json").content("{\"reminderDays\":" + bad + "}"))
                    .andExpect(status().isBadRequest());
        }
    }

    /** The launch dialog sends empty strings for "use the default text"; that must save, not be rejected for a missing {{link}}. */
    @Test
    void blankMessageFieldsMeanDefaultsAndAreAccepted() throws Exception {
        long c = campaign(CREATOR, null).get("id").asLong();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/campaigns/" + c + "/messages")
                .with(CREATOR).with(csrf()).contentType("application/json")
                .content("{\"inviteSubject\":\"\",\"inviteBody\":\"\",\"reminderSubject\":\" \",\"reminderBody\":\"\",\"thankYouBody\":\"\"}"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.inviteBody").doesNotExist());
        // a non-blank body without {{link}} is still refused
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/campaigns/" + c + "/messages")
                .with(CREATOR).with(csrf()).contentType("application/json").content("{\"inviteBody\":\"no link here\"}"))
                .andExpect(status().isBadRequest());
    }
}
