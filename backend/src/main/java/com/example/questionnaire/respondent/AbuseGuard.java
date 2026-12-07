package com.example.questionnaire.respondent;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Map;

/**
 * Sliding-window rate limits for the respondent surface, in memory (per instance; there is no
 * shared store, see docs/RESPONDENTS.md). Keys are a hash of the client address plus what is being
 * limited, so no address sits in memory in the clear. Limits (all configurable):
 * <ul>
 *   <li>open link: 10 submits per hour and 60 page or form loads per minute, per address and campaign;</li>
 *   <li>personal and unsubscribe links: 30 unknown-token answers per minute per address (token guessing).</li>
 * </ul>
 * The client address is the connection's, or the value of {@code app.respondent.client-ip-header}
 * (e.g. {@code X-Real-IP}) when the proxy in front sets one.
 */
@Component
public class AbuseGuard {

    private final Clock clock;
    private final String ipHeader;
    private final int submitsPerHour;
    private final int loadsPerMinute;
    private final int guessesPerMinute;
    private final Map<String, Deque<Long>> hits = new HashMap<>();
    private long lastSweep;

    @Autowired
    public AbuseGuard(@Value("${app.respondent.client-ip-header:}") String ipHeader,
                      @Value("${app.respondent.submits-per-hour:10}") int submitsPerHour,
                      @Value("${app.respondent.loads-per-minute:60}") int loadsPerMinute,
                      @Value("${app.respondent.guesses-per-minute:30}") int guessesPerMinute) {
        this(Clock.systemUTC(), ipHeader, submitsPerHour, loadsPerMinute, guessesPerMinute);
    }

    AbuseGuard(Clock clock, String ipHeader, int submitsPerHour, int loadsPerMinute, int guessesPerMinute) {
        this.clock = clock;
        this.ipHeader = ipHeader == null ? "" : ipHeader.trim();
        this.submitsPerHour = submitsPerHour;
        this.loadsPerMinute = loadsPerMinute;
        this.guessesPerMinute = guessesPerMinute;
    }

    /** Thrown when a limit is hit; {@code retryAfterSeconds} goes in the Retry-After header. */
    public static class TooManyRequests extends RuntimeException {
        private final long retryAfterSeconds;

        public TooManyRequests(long retryAfterSeconds) {
            super("Too many requests; try again later");
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public long getRetryAfterSeconds() {
            return retryAfterSeconds;
        }
    }

    public String client(HttpServletRequest request) {
        String v = ipHeader.isEmpty() ? null : request.getHeader(ipHeader);
        if (v != null && !v.isBlank()) {
            // The last entry is the one the nearest proxy appended; earlier entries are whatever the client sent.
            String[] hops = v.split(",");
            return hops[hops.length - 1].trim();
        }
        return request.getRemoteAddr();
    }

    /** Counts a page or form load of the open link; throws when over the per-minute limit. */
    public void load(HttpServletRequest request, Long campaignId) {
        hit("load:" + campaignId + ":" + client(request), loadsPerMinute, Duration.ofMinutes(1));
    }

    /** Counts a submit of the open link; throws when over the per-hour limit. */
    public void submit(HttpServletRequest request, Long campaignId) {
        hit("submit:" + campaignId + ":" + client(request), submitsPerHour, Duration.ofHours(1));
    }

    /** Throws if this client already made too many wrong-token requests (does not count). */
    public void checkGuessing(HttpServletRequest request) {
        check("guess:" + client(request), guessesPerMinute, Duration.ofMinutes(1), false);
    }

    /** Records one unknown-token request. */
    public void recordMiss(HttpServletRequest request) {
        synchronized (this) {
            window("guess:" + client(request), Duration.ofMinutes(1)).addLast(clock.millis());
        }
    }

    private void hit(String key, int limit, Duration window) {
        check(key, limit, window, true);
    }

    private synchronized void check(String key, int limit, Duration window, boolean count) {
        if (limit <= 0) return;
        Deque<Long> q = window(key, window);
        if (q.size() >= limit) {
            long retry = Math.max(1, (q.peekFirst() + window.toMillis() - clock.millis() + 999) / 1000);
            throw new TooManyRequests(retry);
        }
        if (count) q.addLast(clock.millis());
    }

    /** The key's hit times within the window (older ones dropped); caller holds the lock. */
    private Deque<Long> window(String key, Duration window) {
        long now = clock.millis();
        sweep(now);
        Deque<Long> q = hits.computeIfAbsent(digest(key), k -> new ArrayDeque<>());
        while (!q.isEmpty() && q.peekFirst() <= now - window.toMillis()) q.pollFirst();
        return q;
    }

    private void sweep(long now) {
        if (now - lastSweep < 60_000) return;
        lastSweep = now;
        for (Iterator<Deque<Long>> it = hits.values().iterator(); it.hasNext(); ) {
            Deque<Long> q = it.next();
            if (q.isEmpty() || q.peekLast() < now - 3_600_000L) it.remove();
        }
    }

    private static String digest(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)), 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
