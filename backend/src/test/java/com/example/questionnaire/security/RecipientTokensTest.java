package com.example.questionnaire.security;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RecipientTokensTest {

    @Test
    void tokenIs128BitsAsBase64UrlAndHashIsStableSha256Hex() {
        String t = RecipientTokens.generate();
        assertThat(t).hasSize(22).matches("[A-Za-z0-9_-]{22}"); // 16 bytes -> 22 base64url characters
        assertThat(java.util.Base64.getUrlDecoder().decode(t)).hasSize(16);
        String h = RecipientTokens.hash(t);
        assertThat(h).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(RecipientTokens.hash(t)).isEqualTo(h);
        assertThat(h).isNotEqualTo(t);
        // known vector so the algorithm cannot drift
        assertThat(RecipientTokens.hash("abc")).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void generationsDiffer() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) seen.add(RecipientTokens.generate());
        assertThat(seen).hasSize(1000);
    }

    @Test
    void malformedShapesAreRejectedBeforeAnyLookup() {
        assertThat(RecipientTokens.looksValid(RecipientTokens.generate())).isTrue();
        for (String bad : new String[]{null, "", "short", "x".repeat(23), "x".repeat(21) + "/", "a b".repeat(8), "../../etc/passwd"}) {
            assertThat(RecipientTokens.looksValid(bad)).as(String.valueOf(bad)).isFalse();
        }
    }
}
