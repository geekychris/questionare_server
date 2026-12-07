package com.example.questionnaire.survey;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Machine names: the snake_case identifiers that name a question's column in exports, so a
 * warehouse schema survives rewording. Generated once from the question text, never regenerated.
 */
public final class MachineNames {

    public static final int MAX_LENGTH = 40;
    public static final Pattern VALID = Pattern.compile("[a-z][a-z0-9_]{0,39}");

    /** Export columns a machine name must not collide with. */
    public static final Set<String> RESERVED = Set.of("submission_id", "campaign_id", "survey_id",
            "survey_version", "submitted_at", "respondent", "question", "value", "type", "id");

    private MachineNames() {
    }

    /** {@code What's your favourite colour?} → {@code whats_your_favourite_colour}; empty → {@code question_<position>}. */
    public static String fromText(String text, int position) {
        String s = text == null ? "" : text;
        s = Normalizer.normalize(s, Normalizer.Form.NFKD).replaceAll("\\p{M}+", "");
        s = s.toLowerCase(Locale.ROOT).replaceAll("['’`]", "");
        s = s.replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        if (s.isEmpty()) {
            return "question_" + position;
        }
        if (Character.isDigit(s.charAt(0))) {
            s = "q_" + s;
        }
        s = cap(s, MAX_LENGTH);
        if (RESERVED.contains(s)) {
            s = cap("q_" + s, MAX_LENGTH);
        }
        return s;
    }

    /** {@code base}, or {@code base_2}, {@code base_3}… so the result is not in {@code used}. */
    public static String unique(String base, Set<String> used) {
        if (!used.contains(base)) {
            return base;
        }
        for (int n = 2; ; n++) {
            String suffix = "_" + n;
            String candidate = cap(base, MAX_LENGTH - suffix.length()) + suffix;
            if (!used.contains(candidate)) {
                return candidate;
            }
        }
    }

    public static boolean isValid(String name) {
        return name != null && VALID.matcher(name).matches() && !RESERVED.contains(name);
    }

    private static String cap(String s, int max) {
        if (s.length() <= max) {
            return s;
        }
        return s.substring(0, max).replaceAll("_+$", "");
    }
}
