package com.example.questionnaire.model;

import java.util.Locale;

/** The question types a survey can contain. Stored as the enum name in {@code questions.type}. */
public enum QuestionType {
    SINGLE_CHOICE(true), MULTIPLE_CHOICE(true), RATING(false), NPS(false), SHORT_TEXT(false),
    LONG_TEXT(false), YES_NO(false), DATE(false), OTHER(true);

    private final boolean choice;

    QuestionType(boolean choice) {
        this.choice = choice;
    }

    /** Whether the answer is picked from the question's options. */
    public boolean isChoice() {
        return choice;
    }

    public boolean isText() {
        return this == SHORT_TEXT || this == LONG_TEXT;
    }

    /** The type for a stored or submitted name; null when unknown. Accepts the legacy name TEXT. */
    public static QuestionType parse(String s) {
        if (s == null) {
            return null;
        }
        String v = s.trim().toUpperCase(Locale.ROOT);
        if (v.equals("TEXT")) {
            return SHORT_TEXT;
        }
        try {
            return valueOf(v);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
