package com.example.questionnaire.events;

import com.example.questionnaire.config.SchedulingConfig;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SURVEY-11: a hung event bus must not delay campaign mail. The publisher blocks (as a paused Kafka would)
 * while the real scheduled delivery worker sends the invites through the fake SMTP server.
 */
@TestPropertySource(properties = {"app.mail.worker-enabled=true", "app.mail.worker-poll-millis=300", "app.events.poll-millis=200",
        "app.events.url=http://127.0.0.1:9/unused"})
class SchedulingIsolationTest extends EventsFlowBase {

    static final CountDownLatch RELEASE = new CountDownLatch(1);
    static final CountDownLatch ENTERED = new CountDownLatch(1);
    static final AtomicReference<String> PUBLISH_THREAD = new AtomicReference<>();

    @TestConfiguration
    static class Hung {
        @Bean
        @Primary
        EventPublisher hungPublisher() {
            return e -> {
                PUBLISH_THREAD.set(Thread.currentThread().getName());
                ENTERED.countDown();
                RELEASE.await(60, TimeUnit.SECONDS);
            };
        }
    }

    @Autowired ThreadPoolTaskScheduler taskScheduler;
    @Autowired @Qualifier(SchedulingConfig.EVENTS) ThreadPoolTaskScheduler eventsScheduler;
    @Autowired @Qualifier(SchedulingConfig.WAREHOUSE) ThreadPoolTaskScheduler warehouseScheduler;
    @Autowired EventOutboxRepository outbox;

    @AfterAll
    static void release() {
        RELEASE.countDown();
    }

    @Test
    void theSchedulersAreSeparatePools() {
        assertThat(taskScheduler).isNotSameAs(eventsScheduler).isNotSameAs(warehouseScheduler);
        assertThat(eventsScheduler).isNotSameAs(warehouseScheduler);
        assertThat(taskScheduler.getPoolSize()).isGreaterThanOrEqualTo(0);
        assertThat(taskScheduler.getScheduledThreadPoolExecutor().getCorePoolSize()).isEqualTo(4);
    }

    @Test
    void invitesStillGoOutWhileThePublisherIsHung() throws Exception {
        EventOutbox e = new EventOutbox();
        e.setEventId(ResponseEventFactory.eventId("hung-sub", 1));
        e.setType(ResponseEventFactory.TYPE);
        e.setSubject("hung-sub");
        e.setCampaignId(1L);
        e.setSubmissionId("hung-sub");
        e.setPayload("{\"specversion\":\"1.0\",\"id\":\"" + e.getEventId() + "\",\"type\":\"" + ResponseEventFactory.TYPE
                + "\",\"source\":\"/surveys/1\",\"subject\":\"hung-sub\",\"data\":{\"responseId\":\"hung-sub\"}}");
        e.setNextAttemptAt(LocalDateTime.now().minusSeconds(1));
        outbox.save(e);

        assertThat(ENTERED.await(15, TimeUnit.SECONDS)).as("dispatcher reached the publisher").isTrue();
        assertThat(PUBLISH_THREAD.get()).startsWith("events-sched-");

        var list = importList(CREATOR, "People", PEOPLE);
        long id = campaign(CREATOR, null).get("id").asLong();
        sync(CREATOR, id, list.get("list").get("id").asLong());
        send(CREATOR, id, "invite");

        long deadline = System.currentTimeMillis() + 20_000;
        while (SMTP.messages().size() < 2 && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        assertThat(SMTP.messages()).as("invites sent while the events thread is blocked").hasSize(2);
        assertThat(RELEASE.getCount()).as("publisher still hung").isEqualTo(1);
    }
}
