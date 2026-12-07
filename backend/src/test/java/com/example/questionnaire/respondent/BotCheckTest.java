package com.example.questionnaire.respondent;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class BotCheckTest {

    /** A clock the test moves. */
    static class Tick extends Clock {
        Instant now = Instant.parse("2026-12-07T10:00:00Z");

        void plus(long seconds) {
            now = now.plusSeconds(seconds);
        }

        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId z) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final Tick clock = new Tick();
    private final BotCheck bot = new BotCheck(clock, "secret", true, 3, 3600);

    @Test
    void aStampWorksOnceThenIsRefused() {
        String stamp = bot.stamp(1L);
        clock.plus(5);
        assertThat(bot.accept(1L, stamp, "")).isTrue();
        assertThat(bot.accept(1L, stamp, "")).isFalse();
        assertThat(bot.accept(1L, stamp, null)).isFalse();
    }

    @Test
    void aRejectedAttemptDoesNotBurnTheStamp() {
        String stamp = bot.stamp(1L);
        assertThat(bot.accept(1L, stamp, "")).isFalse(); // too fast
        clock.plus(5);
        assertThat(bot.accept(1L, stamp, "http://spam.example")).isFalse(); // honeypot
        assertThat(bot.accept(2L, stamp, "")).isFalse(); // another campaign
        assertThat(bot.accept(1L, stamp + "x", "")).isFalse(); // forged
        assertThat(bot.accept(1L, stamp, "")).isTrue();
    }

    @Test
    void aStampExpiresAfterTheMaxAge() {
        String stamp = bot.stamp(1L);
        clock.plus(3601);
        assertThat(bot.accept(1L, stamp, "")).isFalse();
    }

    @Test
    void usedStampsAreForgottenOnceTheyCouldNotBeAcceptedAnyway() {
        for (int i = 0; i < 50; i++) {
            String s = bot.stamp(1L);
            clock.plus(4);
            assertThat(bot.accept(1L, s, "")).isTrue();
        }
        assertThat(bot.usedCount()).isEqualTo(50);
        clock.plus(3700);
        String s = bot.stamp(1L);
        clock.plus(4);
        assertThat(bot.accept(1L, s, "")).isTrue(); // triggers the sweep
        assertThat(bot.usedCount()).isEqualTo(1);
    }

    @Test
    void disabledAcceptsEverythingAndRemembersNothing() {
        BotCheck off = new BotCheck(clock, "secret", false, 3, 3600);
        assertThat(off.accept(1L, null, "x")).isTrue();
        assertThat(off.usedCount()).isZero();
    }
}
