package com.example.questionnaire.events;

import com.example.questionnaire.warehouse.WarehouseProperties;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.HexFormat;

/**
 * Pseudonymous respondent ids for the event stream and the warehouse: {@code p-} plus the first 16
 * bytes (hex) of HMAC-SHA256(salt, "c&lt;campaign&gt;:r&lt;recipient&gt;") (":u&lt;sub&gt;" for sign-in campaigns).
 * Scoped per campaign, so the warehouse cannot join one person across campaigns. There is no random
 * fallback salt: one that changed per start would break continuity, so events and the sink refuse to
 * start without one.
 */
@Component
public class Pseudonymizer {

    private final byte[] salt;
    private final boolean required;
    private String saltError;

    @Autowired
    public Pseudonymizer(PseudonymProperties props, EventProperties events, WarehouseProperties warehouse) {
        this(resolve(props), events.isEnabled() || warehouse.enabled());
        this.saltError = readError(props);
    }

    private Pseudonymizer(String salt, boolean required) {
        this.salt = salt.getBytes(StandardCharsets.UTF_8);
        this.required = required;
    }

    /** A pseudonymizer with the given salt (tests, tools); a blank salt is rejected when used. */
    public static Pseudonymizer of(String salt) {
        return new Pseudonymizer(salt == null ? "" : salt.trim(), true);
    }

    private static String resolve(PseudonymProperties p) {
        if (!p.getSalt().isEmpty() || p.getSaltFile().isEmpty()) {
            return p.getSalt();
        }
        try {
            return Files.readString(Path.of(p.getSaltFile()), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    private static String readError(PseudonymProperties p) {
        if (!p.getSalt().isEmpty() || p.getSaltFile().isEmpty()) {
            return null;
        }
        try {
            Files.readString(Path.of(p.getSaltFile()), StandardCharsets.UTF_8);
            return null;
        } catch (IOException | RuntimeException e) {
            return "cannot read WAREHOUSE_PSEUDONYM_SALT_FILE " + p.getSaltFile() + ": " + e;
        }
    }

    @PostConstruct
    public void validate() {
        if (required && salt.length == 0) {
            throw new IllegalStateException("WAREHOUSE_PSEUDONYM_SALT (or WAREHOUSE_PSEUDONYM_SALT_FILE) must be set "
                    + "when app.events.enabled or the warehouse sink is on: a missing salt would change every respondent id"
                    + (saltError == null ? "" : " (" + saltError + ")"));
        }
    }

    public boolean configured() {
        return salt.length > 0;
    }

    /** Pseudonym of a personal-link recipient. */
    public String recipient(long campaignId, long recipientId) {
        return hash("c" + campaignId + ":r" + recipientId);
    }

    /** Pseudonym of a signed-in respondent; the raw subject never leaves the app. */
    public String user(long campaignId, String sub) {
        return hash("c" + campaignId + ":u" + sub);
    }

    /**
     * Pseudonymous id of one answer for LabelHive: {@code lbl-} plus HMAC of campaign, submission and question. Scoped
     * per campaign and question, so LabelHive can neither link two answers of one person nor a person across campaigns.
     * The mapping back to the submission exists only in this app.
     */
    public String item(long campaignId, String submissionId, String question) {
        return "lbl-" + hash("c" + campaignId + ":s" + submissionId + ":q" + question).substring(2);
    }

    private String hash(String input) {
        if (salt.length == 0) {
            throw new IllegalStateException("pseudonym salt is not configured");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(salt, "HmacSHA256"));
            byte[] d = mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
            return "p-" + HexFormat.of().formatHex(d, 0, 16);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
