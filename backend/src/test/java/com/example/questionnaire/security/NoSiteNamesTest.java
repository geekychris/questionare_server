package com.example.questionnaire.security;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** S4: the app is generic; nothing under src/main names a site or hard-codes provider paths. */
class NoSiteNamesTest {

    private static final Pattern SITE = Pattern.compile("(?i)cloud-?stack|hitorro");
    private static final Pattern PROVIDER_PATH = Pattern.compile("/oidc/(authorize|token|keys|end_session)");

    @Test
    void srcMainHasNoSiteNames() throws IOException {
        Path main = Path.of("src/main");
        List<String> hits;
        try (Stream<Path> files = Files.walk(main)) {
            hits = files.filter(Files::isRegularFile).flatMap(f -> {
                try {
                    String text = Files.readString(f);
                    boolean bad = SITE.matcher(text).find()
                            || (f.toString().endsWith(".java") && PROVIDER_PATH.matcher(text).find());
                    return bad ? Stream.of(f.toString()) : Stream.<String>empty();
                } catch (IOException e) {
                    return Stream.empty(); // binary
                }
            }).toList();
        }
        assertThat(hits).isEmpty();
    }
}
