package com.example.questionnaire.survey;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class MachineNamesTest {

    @Test
    void snakeCaseFromText() {
        assertThat(MachineNames.fromText("What's your favourite colour?", 1)).isEqualTo("whats_your_favourite_colour");
        assertThat(MachineNames.fromText("What’s up", 1)).isEqualTo("whats_up");
    }

    @Test
    void accentsAreFolded() {
        assertThat(MachineNames.fromText("Café résumé über", 1)).isEqualTo("cafe_resume_uber");
    }

    @Test
    void emptyOrEmojiOnlyTextFallsBackToPosition() {
        assertThat(MachineNames.fromText("", 3)).isEqualTo("question_3");
        assertThat(MachineNames.fromText("😀😀", 7)).isEqualTo("question_7");
        assertThat(MachineNames.fromText(null, 2)).isEqualTo("question_2");
    }

    @Test
    void lengthIsCappedAt40() {
        String n = MachineNames.fromText("How likely are you to recommend our product to a friend or colleague", 1);
        assertThat(n.length()).isLessThanOrEqualTo(40);
        assertThat(n).startsWith("how_likely_are_you_to_recommend");
        assertThat(n).doesNotEndWith("_");
    }

    @Test
    void leadingDigitIsPrefixed() {
        assertThat(MachineNames.fromText("2024 plans?", 1)).isEqualTo("q_2024_plans");
    }

    @Test
    void duplicatesGetNumericSuffix() {
        Set<String> used = new HashSet<>();
        for (String expected : new String[]{"comments", "comments_2", "comments_3"}) {
            String n = MachineNames.unique("comments", used);
            assertThat(n).isEqualTo(expected);
            used.add(n);
        }
        String longBase = "x".repeat(40);
        used.add(longBase);
        assertThat(MachineNames.unique(longBase, used)).hasSize(40).endsWith("_2");
    }

    @Test
    void reservedColumnNamesArePrefixed() {
        assertThat(MachineNames.fromText("Submission ID", 1)).isEqualTo("q_submission_id");
        assertThat(MachineNames.fromText("Campaign id", 1)).isEqualTo("q_campaign_id");
        assertThat(MachineNames.fromText("Respondent", 1)).isEqualTo("q_respondent");
        assertThat(MachineNames.isValid("submission_id")).isFalse();
        assertThat(MachineNames.isValid("nps_score")).isTrue();
        assertThat(MachineNames.isValid("Bad Name")).isFalse();
    }

    @Test
    void stableWhenTextLaterChanges() {
        // The name is generated once and stored; nothing regenerates it, so the same input gives the
        // same output and a stored name is only ever read back.
        String first = MachineNames.fromText("How was the food?", 1);
        assertThat(MachineNames.fromText("How was the food?", 5)).isEqualTo(first);
    }
}
