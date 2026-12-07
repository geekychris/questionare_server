package com.example.questionnaire.events;

import com.example.questionnaire.warehouse.WarehouseProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PseudonymizerTest {

    @Test
    void sameInputAndSaltGiveTheSameIdAndEitherChangingChangesIt() {
        Pseudonymizer a = Pseudonymizer.of("salt-1");
        assertThat(a.recipient(1, 7)).isEqualTo(Pseudonymizer.of("salt-1").recipient(1, 7)).matches("p-[0-9a-f]{32}");
        assertThat(a.recipient(2, 7)).isNotEqualTo(a.recipient(1, 7)); // not joinable across campaigns
        assertThat(Pseudonymizer.of("salt-2").recipient(1, 7)).isNotEqualTo(a.recipient(1, 7));
        assertThat(a.user(1, "sub-1")).isNotEqualTo(a.user(1, "sub-2")).doesNotContain("sub-1");
    }

    @Test
    void theIdCannotBeDerivedFromTheNumericRecipientIdWithoutTheSalt() {
        assertThat(Pseudonymizer.of("salt-1").recipient(1, 7)).doesNotContain("r-7").isNotEqualTo("p-7");
    }

    @Test
    void anUnreadableSaltFileIsNamedInTheStartupError() {
        EventProperties events = new EventProperties();
        events.setEnabled(true);
        PseudonymProperties p = new PseudonymProperties();
        p.setSaltFile("/nonexistent/salt-file");
        assertThatThrownBy(() -> new Pseudonymizer(p, events, new WarehouseProperties()).validate())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("/nonexistent/salt-file");
    }

    @Test
    void aBlankSaltIsRejectedWhenEventsOrTheSinkAreOn() {
        EventProperties events = new EventProperties();
        events.setEnabled(true);
        assertThatThrownBy(() -> new Pseudonymizer(new PseudonymProperties(), events, new WarehouseProperties()).validate())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("WAREHOUSE_PSEUDONYM_SALT");
        WarehouseProperties wh = new WarehouseProperties();
        wh.setUrl("jdbc:trino://x:8080");
        assertThatThrownBy(() -> new Pseudonymizer(new PseudonymProperties(), new EventProperties(), wh).validate())
                .isInstanceOf(IllegalStateException.class);
        // everything off: no salt needed
        new Pseudonymizer(new PseudonymProperties(), new EventProperties(), new WarehouseProperties()).validate();
        assertThatThrownBy(() -> Pseudonymizer.of(" ").recipient(1, 1)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theSaltCanComeFromAFile(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Path f = dir.resolve("salt");
        java.nio.file.Files.writeString(f, "from-file\n");
        PseudonymProperties p = new PseudonymProperties();
        p.setSaltFile(f.toString());
        EventProperties events = new EventProperties();
        events.setEnabled(true);
        Pseudonymizer fromFile = new Pseudonymizer(p, events, new WarehouseProperties());
        fromFile.validate();
        assertThat(fromFile.recipient(1, 1)).isEqualTo(Pseudonymizer.of("from-file").recipient(1, 1));
    }
}
