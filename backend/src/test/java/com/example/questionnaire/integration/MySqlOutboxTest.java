package com.example.questionnaire.integration;

import com.example.questionnaire.events.EventOutbox;
import com.example.questionnaire.events.EventOutboxRepository;
import com.example.questionnaire.events.ResponseEventFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * On a real MySQL the event outbox's payload column must be MEDIUMTEXT (an unsized @Lob is TINYTEXT, 255 bytes).
 * Skipped, not failed, where Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@TestPropertySource(properties = {"app.events.enabled=true", "app.pseudonym.salt=test-salt"})
class MySqlOutboxTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4").withDatabaseName("questionare");

    @DynamicPropertySource
    static void db(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", MYSQL::getJdbcUrl);
        r.add("spring.datasource.username", MYSQL::getUsername);
        r.add("spring.datasource.password", MYSQL::getPassword);
        r.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
        r.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.MySQLDialect");
        r.add("spring.jpa.hibernate.ddl-auto", () -> "update");
        r.add("spring.jpa.defer-datasource-initialization", () -> "false");
        r.add("spring.sql.init.mode", () -> "never");
    }

    @Autowired EventOutboxRepository outbox;
    @Autowired JdbcTemplate jdbc;

    @Test
    void thePayloadColumnHoldsMoreThanSixtyFiveThousandBytes() {
        assertThat(jdbc.queryForObject("select data_type from information_schema.columns where table_schema = database() "
                + "and table_name = 'event_outbox' and column_name = 'payload'", String.class)).isEqualToIgnoringCase("mediumtext");
        EventOutbox e = new EventOutbox();
        e.setEventId(ResponseEventFactory.eventId("big", 1));
        e.setType(ResponseEventFactory.TYPE);
        e.setSubject("big");
        e.setCampaignId(1L);
        e.setSubmissionId("big");
        e.setPayload("x".repeat(200_000));
        e.setStatus(EventOutbox.Status.UNPUBLISHED);
        EventOutbox saved = outbox.saveAndFlush(e);
        assertThat(outbox.findById(saved.getSeq()).orElseThrow().getPayload()).hasSize(200_000);
    }
}
