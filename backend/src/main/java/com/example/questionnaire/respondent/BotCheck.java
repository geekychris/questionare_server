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
import java.util.HashMap;
import java.util.Map;

/**
 * A basic bot check for the anonymous open link, with no third party: the form comes with a signed
 * stamp (HMAC-SHA256 over campaign, issue time and a random nonce); a submit must echo it, arrive at least
 * {@code min-fill-seconds} (3) and at most {@code stamp-max-age-seconds} (default 1 hour) later, and leave
 * the hidden {@code website} field empty. A stamp is single-use: once a submit passes with it, it is
 * remembered (in memory, until it would expire anyway) and refused again; a failed attempt does not burn it. Every failure looks the same to the caller. A real CAPTCHA can replace this class.
 */
@Component
public class BotCheck {

    /** Upper bound on remembered used stamps; past it the oldest-expiring are dropped (the rate limit still applies). */
    static final int MAX_USED = 100_000;

    private final Clock clock;
    private final byte[] secret;
    private final boolean enabled;
    private final int minFillSeconds;
    private final long maxAgeSeconds;
    /** MAC of each used stamp -> the epoch second it was issued at (so it can be forgotten once expired). */
    private final Map<String, Long> used = new HashMap<>();
    private long lastSweep;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public BotCheck(@Value("${app.respondent.secret:}") String secret,
                    @Value("${app.respondent.bot-check:true}") boolean enabled,
                    @Value("${app.respondent.min-fill-seconds:3}") int minFillSeconds,
                    @Value("${app.respondent.stamp-max-age-seconds:3600}") long maxAgeSeconds) {
        this(Clock.systemUTC(), secret, enabled, minFillSeconds, maxAgeSeconds);
    }

    BotCheck(Clock clock, String secret, boolean enabled, int minFillSeconds, long maxAgeSeconds) {
        this.clock = clock;
        this.maxAgeSeconds = maxAgeSeconds;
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
        byte[] n = new byte[9];
        random.nextBytes(n); // makes every stamp distinct, so single use is per stamp and not per second
        String nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(n);
        return at + "." + nonce + "." + mac(campaignId + ":" + at + ":" + nonce);
    }

    /** True when the submit passes: valid, unused stamp for this campaign, old enough, not stale, honeypot empty. */
    public synchronized boolean accept(Long campaignId, String stamp, String honeypot) {
        if (!enabled) return true;
        if (honeypot != null && !honeypot.isEmpty()) return false;
        if (stamp == null) return false;
        String[] parts = stamp.split("\\.", -1);
        if (parts.length != 3 || parts[1].isEmpty() || parts[1].length() > 32) return false;
        long at;
        try {
            at = Long.parseLong(parts[0]);
        } catch (NumberFormatException e) {
            return false;
        }
        String expected = mac(campaignId + ":" + at + ":" + parts[1]);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), parts[2].getBytes(StandardCharsets.UTF_8))) {
            return false;
        }
        long now = clock.instant().getEpochSecond();
        long age = now - at;
        if (age < minFillSeconds || age > maxAgeSeconds) return false;
        sweep(now);
        if (used.containsKey(expected)) return false;
        if (used.size() >= MAX_USED) {
            // full: forget the oldest-issued stamp (it is the nearest to expiring)
            used.entrySet().stream().min(Map.Entry.comparingByValue()).ifPresent(e -> used.remove(e.getKey()));
        }
        used.put(expected, at);
        return true;
    }

    /** How many used stamps are remembered (for tests). */
    synchronized int usedCount() {
        return used.size();
    }

    private void sweep(long now) {
        if (now - lastSweep < 60) return;
        lastSweep = now;
        used.values().removeIf(at -> now - at > maxAgeSeconds);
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
