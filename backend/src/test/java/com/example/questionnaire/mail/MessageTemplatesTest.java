package com.example.questionnaire.mail;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MessageTemplatesTest {

    private static Map<String, String> values(String name) {
        return Map.of("name", name, "link", "https://s.example/r/k/abc", "survey", "Lunch", "close_date", "soon",
                "unsubscribe_link", "https://s.example/r/u/xyz");
    }

    @Test
    void nameAndLinkAreReplaced() {
        assertThat(MessageTemplates.render("Hi {{name}}, go to {{ link }}", values("Ann"))).isEqualTo("Hi Ann, go to https://s.example/r/k/abc");
    }

    @Test
    void unknownPlaceholderIsRejectedOnSaveAndInviteNeedsLink() {
        assertThatThrownBy(() -> MessageTemplates.validate("body", "Hi {{nam}} {{link}}", 4000, true))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("unknown placeholder");
        assertThatThrownBy(() -> MessageTemplates.validate("body", "Hello {{name}}", 4000, true))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("{{link}}");
        MessageTemplates.validate("subject", "Hello {{name}}", 200, false); // no link needed in a subject
        MessageTemplates.validate("body", "Hello {{name}} {{link}} {{survey}} {{close_date}} {{unsubscribe_link}}", 4000, true);
    }

    @Test
    void lineBreaksInANameCannotReachTheSubjectOrAddAHeader() {
        String subject = MessageTemplates.subjectLine(MessageTemplates.render("Hi {{name}}", values("Ann\r\nBcc: evil@x.org")));
        assertThat(subject).doesNotContain("\r").doesNotContain("\n");
        MailService.checkHeaderValue("subject", subject); // does not throw
    }

    @Test
    void htmlInANameStaysPlainTextAndLongNamesAreCapped() {
        assertThat(MessageTemplates.render("{{name}}", values("<b>x</b>"))).isEqualTo("<b>x</b>");
        assertThat(MessageTemplates.capped("n".repeat(500))).hasSizeLessThanOrEqualTo(MessageTemplates.MAX_VALUE);
    }

    @Test
    void aNameCannotInjectAPlaceholder() {
        assertThat(MessageTemplates.render("{{name}}", values("{{link}}"))).isEqualTo("{{link}}");
    }

    @Test
    void defaultsAreValidAndUnsubscribeIsAppendedWhenAbsent() {
        MessageTemplates.validate("body", MessageTemplates.DEFAULT_INVITE_BODY, 4000, true);
        MessageTemplates.validate("body", MessageTemplates.DEFAULT_REMINDER_BODY, 4000, true);
        String body = MessageTemplates.render(MessageTemplates.withUnsubscribe(MessageTemplates.DEFAULT_INVITE_BODY), values("Ann"));
        assertThat(body).contains("https://s.example/r/u/xyz").contains("https://s.example/r/k/abc");
        String own = MessageTemplates.withUnsubscribe("x {{link}} {{unsubscribe_link}}");
        assertThat(own.split("\\{\\{unsubscribe_link}}", -1)).hasSize(2); // not added twice
    }
}
