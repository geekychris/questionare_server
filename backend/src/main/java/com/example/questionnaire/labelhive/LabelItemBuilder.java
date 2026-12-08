package com.example.questionnaire.labelhive;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The one place that decides what leaves this system for LabelHive. The payload is built from a fixed allowlist
 * ({@code text}, {@code question}, and only when the owner opted in, {@code attributes}), never by copying a model.
 * Email addresses and phone numbers are scrubbed from the answer text unless redaction is switched off (best effort).
 * Email, name and recipient id can never be sent as attributes, whatever the opt-in.
 */
public final class LabelItemBuilder {

    /** Attribute keys that are identity, not segment: refused even when asked for. */
    static final Set<String> NEVER = Set.of("email", "e-mail", "mail", "name", "full_name", "fullname", "first_name", "last_name",
            "recipient", "recipient_id", "recipientid", "id", "phone", "token", "submission_id", "submissionid");

    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+'-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+");
    private static final Pattern PHONE = Pattern.compile("(?<![\\w])\\+?\\d[\\d\\s().-]{6,}\\d(?![\\w])");

    private LabelItemBuilder() {
    }

    public static boolean allowedAttributeKey(String key) {
        return key != null && !key.isBlank() && !NEVER.contains(key.trim().toLowerCase(Locale.ROOT));
    }

    public static String scrub(String text) {
        if (text == null) {
            return "";
        }
        return PHONE.matcher(EMAIL.matcher(text).replaceAll("[email]")).replaceAll("[phone]");
    }

    /**
     * The {@code payload} of one item. {@code attributes} are the respondent's recipient attributes and are used only
     * when {@code attributeKeys} is non-empty (the owner's opt-in), restricted to those keys.
     */
    public static Map<String, Object> payload(String text, String questionText, boolean redact,
                                              Map<String, String> attributes, List<String> attributeKeys) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("text", redact ? scrub(text) : text);
        p.put("question", questionText == null ? "" : questionText);
        if (attributes != null && attributeKeys != null && !attributeKeys.isEmpty()) {
            Map<String, String> picked = new LinkedHashMap<>();
            for (String k : attributeKeys) {
                if (allowedAttributeKey(k) && attributes.get(k) != null) {
                    picked.put(k, attributes.get(k));
                }
            }
            if (!picked.isEmpty()) {
                p.put("attributes", picked);
            }
        }
        return p;
    }

    /** One LabelHive unit: {@code externalId}, {@code payload} and, for a gold item, {@code goldAnswer}. */
    public static Map<String, Object> unit(String externalId, Map<String, Object> payload, Object goldAnswer) {
        Map<String, Object> u = new LinkedHashMap<>();
        u.put("externalId", externalId);
        u.put("payload", payload);
        if (goldAnswer != null) {
            u.put("goldAnswer", goldAnswer);
        }
        return u;
    }
}
