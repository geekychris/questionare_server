package com.example.questionnaire.events;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/** Widens {@code event_outbox.payload} to MEDIUMTEXT on MySQL when an earlier schema left a smaller text type (as for webhooks). */
@Component
public class OutboxSchemaFix {

    private static final Logger log = LoggerFactory.getLogger(OutboxSchemaFix.class);

    private final JdbcTemplate jdbc;

    public OutboxSchemaFix(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void widenPayload() {
        try {
            String product = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getDatabaseProductName());
            if (product == null || !product.toLowerCase(Locale.ROOT).contains("mysql")) {
                return;
            }
            List<String> types = jdbc.queryForList("select data_type from information_schema.columns where table_schema = database() "
                    + "and table_name = 'event_outbox' and column_name = 'payload'", String.class);
            if (!types.isEmpty() && List.of("tinytext", "text").contains(types.get(0).toLowerCase(Locale.ROOT))) {
                jdbc.execute("alter table event_outbox modify payload mediumtext not null");
                log.info("event_outbox.payload widened from {} to mediumtext", types.get(0));
            }
        } catch (RuntimeException e) {
            log.warn("could not check event_outbox.payload: {}", e.toString());
        }
    }
}
