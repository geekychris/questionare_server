package com.example.questionnaire.respondent;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;

/**
 * A basic bot check for the anonymous open link, with no third party: the form comes with a signed
 * stamp (HMAC-SHA256 over campaign and issue time); a submit must echo it, arrive at least
 * {@code min-fill-seconds} (3) and at most 24 hours later, and leave the hidden {@code website}
 * field empty. Every failure looks the same to the caller. A real CAPTCHA can replace this class.
 */
@Component
public class BotCheck {

    static final long MAX_AGE_SECONDS = 24 * 3600;

    private final Clock clock;
    private final byte[] secret;
    private final boolean enabled;
    private final int minFillSeconds;

    @Autowired
    public BotCheck(@Value("${app.respondent.secret:}") String secret,
                    @Value("${app.respondent.bot-check:true}") boolean enabled,
                    @Value("${app.respondent.min-fill-seconds:3}") int minFillSeconds) {
        this(Clock.systemUTC(), secret, enabled, minFillSeconds);
    }

    BotCheck(Clock clock, String secret, boolean enabled, int minFillSeconds) {
        this.clock = clock;
        this.enabled = enabled;
        this.minFillSeconds = minFillSeconds;
        if (secret == null || secret.isBlank()) {
            byte[] b = new byte[32];
            new SecureRandom().nextBytes(b);
            this.secret = b; // random per boot: stamps do not survive a restart, which only costs a reload
        } else {
            this.secret = secret.getBytes(StandardCharsets.UTF_8);
        }
    }

    public boolean enabled() {
        return enabled;
    }

    /** A stamp for a form of this campaign, issued now. */
    public String stamp(Long campaignId) {
        long at = clock.instant().getEpochSecond();
        return at + "." + mac(campaignId + ":" + at);
    }

    /** True when the submit passes: valid stamp for this campaign, old enough, not stale, honeypot empty. */
    public boolean accept(Long campaignId, String stamp, String honeypot) {
        if (!enabled) return true;
        if (honeypot != null && !honeypot.isEmpty()) return false;
        if (stamp == null) return false;
        int dot = stamp.indexOf('.');
        if (dot < 1) return false;
        long at;
        try {
            at = Long.parseLong(stamp.substring(0, dot));
        } catch (NumberFormatException e) {
            return false;
        }
        String expected = mac(campaignId + ":" + at);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), stamp.substring(dot + 1).getBytes(StandardCharsets.UTF_8))) {
            return false;
        }
        long age = clock.instant().getEpochSecond() - at;
        return age >= minFillSeconds && age <= MAX_AGE_SECONDS;
    }

    private String mac(String data) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(secret, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(m.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
