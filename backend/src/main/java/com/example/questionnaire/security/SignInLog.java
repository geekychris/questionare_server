package com.example.questionnaire.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One INFO line per sign-in outcome (success, refusal, local failure), in a fixed format.
 * Only the subject and username are logged, never a token, password or secret.
 */
public final class SignInLog {

    private static final Logger log = LoggerFactory.getLogger("com.example.questionnaire.signin");

    private SignInLog() {
    }

    public static void ok(String sub, String username, String method) {
        log.info("sign-in ok sub={} username={} method={}", clean(sub), clean(username), method);
    }

    public static void refused(String sub, String username, String reason) {
        log.info("sign-in refused sub={} username={} reason={}", clean(sub), clean(username), reason);
    }

    public static void failed(String method, String username, String reason) {
        log.info("sign-in failed method={} username={} reason={}", method, clean(username), reason);
    }

    /** Keeps a hostile value from forging log lines. */
    static String clean(String s) {
        if (s == null || s.isEmpty()) {
            return "-";
        }
        String t = s.length() > 128 ? s.substring(0, 128) : s;
        return t.replaceAll("[\\p{Cntrl}\\s]+", "_");
    }
}
