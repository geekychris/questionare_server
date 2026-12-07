package com.example.questionnaire.mail;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The campaign email templates. Strict on purpose: only the placeholders in {@link #PLACEHOLDERS}
 * exist, an unknown one is refused when the template is saved, and nothing is ever HTML (messages
 * are plain text). Values are sanitised here: control characters (CR/LF included) become spaces and
 * long values are capped, so a name can never add a header or a second line to a subject.
 */
public final class MessageTemplates {

    public static final Set<String> PLACEHOLDERS = Set.of("name", "link", "survey", "close_date", "unsubscribe_link");
    public static final int MAX_SUBJECT = 200;
    public static final int MAX_BODY = 4000;
    public static final int MAX_VALUE = 120;

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([^{}\\s]*)\\s*}}");

    public static final String DEFAULT_INVITE_SUBJECT = "You're invited: {{survey}}";
    public static final String DEFAULT_INVITE_BODY = """
            Hi {{name}},

            Please take a few minutes to answer our survey "{{survey}}".

            Your personal link (please don't forward it):
            {{link}}

            It closes on {{close_date}}.
            """;
    public static final String DEFAULT_REMINDER_SUBJECT = "Reminder: {{survey}}";
    public static final String DEFAULT_REMINDER_BODY = """
            Hi {{name}},

            A quick reminder: we haven't received your answers to "{{survey}}" yet.

            Your personal link:
            {{link}}

            It closes on {{close_date}}.
            """;
    public static final String DEFAULT_THANK_YOU_TITLE = "Thank you!";
    public static final String DEFAULT_THANK_YOU_BODY = "Your answers were recorded. You can close this page.";

    private static final String UNSUBSCRIBE_FOOTER = "\n--\nYou get this because you were invited to this survey. "
            + "To stop all survey emails to this address: {{unsubscribe_link}}\n";

    private MessageTemplates() {
    }

    /** Checks a template at save time; {@code requireLink} for the invite and reminder bodies. */
    public static void validate(String what, String template, int max, boolean requireLink) {
        if (template == null) return;
        if (template.length() > max) {
            throw bad(what + " is longer than " + max + " characters");
        }
        boolean hasLink = false;
        Matcher m = PLACEHOLDER.matcher(template);
        while (m.find()) {
            String p = m.group(1);
            if (!PLACEHOLDERS.contains(p)) {
                throw bad(what + " uses an unknown placeholder {{" + p + "}}; allowed: {{name}}, {{link}}, {{survey}}, {{close_date}}, {{unsubscribe_link}}");
            }
            if (p.equals("link")) hasLink = true;
        }
        if (requireLink && !hasLink) {
            throw bad(what + " must contain {{link}}");
        }
    }

    /** Renders; every value is made plain text. Unknown placeholders (not possible after validation) become empty. */
    public static String render(String template, Map<String, String> values) {
        Map<String, String> v = new LinkedHashMap<>();
        values.forEach((k, val) -> v.put(k, plain(val)));
        Matcher m = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(out, Matcher.quoteReplacement(v.getOrDefault(m.group(1), "")));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** The body, with the unsubscribe footer added when the template has no {{unsubscribe_link}}. */
    public static String withUnsubscribe(String body) {
        return PLACEHOLDER.matcher(body).results().anyMatch(r -> r.group(1).equals("unsubscribe_link"))
                ? body : body.stripTrailing() + "\n" + UNSUBSCRIBE_FOOTER;
    }

    /** Subject lines: one line, no control characters. */
    public static String subjectLine(String s) {
        return plain(s).length() > MAX_SUBJECT ? plain(s).substring(0, MAX_SUBJECT) : plain(s);
    }

    static String plain(String s) {
        if (s == null) return "";
        String t = s.replaceAll("[\\p{Cntrl}]+", " ").replaceAll("\\s+", " ").trim();
        return t.length() > 2000 ? t.substring(0, 2000) : t;
    }

    /** A person's name or the survey title as a placeholder value: plain, capped at {@link #MAX_VALUE}. */
    public static String capped(String s) {
        String t = plain(s);
        return t.length() > MAX_VALUE ? t.substring(0, MAX_VALUE - 1) + "…" : t;
    }

    private static ResponseStatusException bad(String m) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, m);
    }
}
