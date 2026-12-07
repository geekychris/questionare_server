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
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Sliding-window rate limits for the respondent surface, in memory (per instance; there is no
 * shared store, see docs/RESPONDENTS.md). Keys are a hash of the client address plus what is being
 * limited, so no address sits in memory in the clear. Limits (all configurable):
 * <ul>
 *   <li>open link: 10 submits per hour and 60 page or form loads per minute, per address and campaign;</li>
 *   <li>personal and unsubscribe links: 30 unknown-token answers per minute per address (token guessing).</li>
 * </ul>
 * The client address is the connection's. A forwarded header ({@code app.respondent.client-ip-header},
 * e.g. {@code X-Forwarded-For} or {@code X-Real-IP}) is read only when the connection comes from one of
 * {@code app.respondent.trusted-proxies} (comma-separated addresses or CIDRs); from anyone else the header
 * is ignored, so a client cannot choose its own address. With a hop list the rightmost entry that is not
 * itself a trusted proxy is the client. With no trusted proxies configured the header is never used.
 */
@Component
public class AbuseGuard {

    private final Clock clock;
    private final String ipHeader;
    private final List<Cidr> trusted;
    private final int submitsPerHour;
    private final int loadsPerMinute;
    private final int guessesPerMinute;
    private final Map<String, Deque<Long>> hits = new HashMap<>();
    private long lastSweep;

    @Autowired
    public AbuseGuard(@Value("${app.respondent.client-ip-header:}") String ipHeader,
                      @Value("${app.respondent.trusted-proxies:}") String trustedProxies,
                      @Value("${app.respondent.submits-per-hour:10}") int submitsPerHour,
                      @Value("${app.respondent.loads-per-minute:60}") int loadsPerMinute,
                      @Value("${app.respondent.guesses-per-minute:30}") int guessesPerMinute) {
        this(Clock.systemUTC(), ipHeader, trustedProxies, submitsPerHour, loadsPerMinute, guessesPerMinute);
    }

    AbuseGuard(Clock clock, String ipHeader, String trustedProxies, int submitsPerHour, int loadsPerMinute, int guessesPerMinute) {
        this.clock = clock;
        this.ipHeader = ipHeader == null ? "" : ipHeader.trim();
        this.trusted = Cidr.parseList(trustedProxies);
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
        // ClientAddressCapture saw the request before ForwardedHeaderFilter rewrote the address and hid the header
        Object seen = request.getAttribute(ClientAddressCapture.PEER);
        String peer = seen instanceof String p ? p : request.getRemoteAddr();
        if (ipHeader.isEmpty() || trusted.isEmpty() || !isTrusted(peer)) {
            return peer; // not behind a configured proxy: whatever the header says is the client's own claim
        }
        Object raw = request.getAttribute(ClientAddressCapture.FORWARDED);
        String v = raw instanceof String r ? r : request.getHeader(ipHeader);
        if (v == null || v.isBlank()) return peer;
        // Walk from the nearest hop outwards, skipping our own proxies; the first other address is the client.
        String[] hops = v.split(",");
        for (int i = hops.length - 1; i >= 0; i--) {
            String hop = hops[i].trim();
            if (Cidr.parseAddress(hop) == null) return peer; // malformed: do not guess
            if (!isTrusted(hop)) return hop;
        }
        return peer; // every hop was a trusted proxy
    }

    private boolean isTrusted(String address) {
        byte[] a = Cidr.parseAddress(address);
        return a != null && trusted.stream().anyMatch(c -> c.contains(a));
    }

    /** An address or CIDR block of trusted proxies (IPv4 or IPv6, literal addresses only: no DNS lookups). */
    record Cidr(byte[] net, int bits) {
        static List<Cidr> parseList(String s) {
            if (s == null || s.isBlank()) return List.of();
            java.util.ArrayList<Cidr> out = new java.util.ArrayList<>();
            for (String part : s.split(",")) {
                String p = part.trim();
                if (p.isEmpty()) continue;
                int slash = p.indexOf('/');
                byte[] net = Cidr.parseAddress(slash < 0 ? p : p.substring(0, slash));
                if (net == null) throw new IllegalArgumentException("app.respondent.trusted-proxies: not an address or CIDR: " + p);
                int bits = slash < 0 ? net.length * 8 : Integer.parseInt(p.substring(slash + 1).trim());
                if (bits < 0 || bits > net.length * 8) throw new IllegalArgumentException("app.respondent.trusted-proxies: bad prefix length: " + p);
                out.add(new Cidr(net, bits));
            }
            return List.copyOf(out);
        }

        /** The bytes of a literal IP address, or null (never resolves host names). */
        static byte[] parseAddress(String s) {
            if (s == null || s.isEmpty() || !s.matches("[0-9a-fA-F:.]+")) return null;
            try {
                byte[] b = InetAddress.getByName(s).getAddress();
                // an IPv4-mapped IPv6 literal is the same peer as the IPv4 address
                return b;
            } catch (UnknownHostException e) {
                return null;
            }
        }

        boolean contains(byte[] addr) {
            if (addr.length != net.length) return false;
            int full = bits / 8;
            for (int i = 0; i < full; i++) if (addr[i] != net[i]) return false;
            int rem = bits % 8;
            if (rem == 0) return true;
            int mask = 0xFF << (8 - rem);
            return (addr[full] & mask) == (net[full] & mask);
        }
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
