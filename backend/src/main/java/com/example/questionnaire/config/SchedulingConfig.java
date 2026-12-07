package com.example.questionnaire.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * Scheduler pools (SURVEY-11). The event outbox dispatcher (Kafka/HTTP) and the warehouse sink (Trino) can
 * hang on an unreachable backend; each gets its own single thread so a stuck call never delays campaign
 * mail, webhooks or reminders, which stay on the default {@code taskScheduler}. Declaring any
 * TaskScheduler bean switches off Boot's auto-configured one, so the default is declared here too.
 */
@Configuration
public class SchedulingConfig {

    public static final String EVENTS = "eventsTaskScheduler";
    public static final String WAREHOUSE = "warehouseTaskScheduler";

    @Bean(destroyMethod = "shutdown")
    public ThreadPoolTaskScheduler taskScheduler() {
        return pool(4, "scheduling-");
    }

    @Bean(name = EVENTS, destroyMethod = "shutdown")
    public ThreadPoolTaskScheduler eventsTaskScheduler() {
        return pool(1, "events-sched-");
    }

    @Bean(name = WAREHOUSE, destroyMethod = "shutdown")
    public ThreadPoolTaskScheduler warehouseTaskScheduler() {
        return pool(1, "warehouse-sched-");
    }

    private static ThreadPoolTaskScheduler pool(int size, String prefix) {
        ThreadPoolTaskScheduler s = new ThreadPoolTaskScheduler();
        s.setPoolSize(size);
        s.setThreadNamePrefix(prefix);
        s.setRemoveOnCancelPolicy(true);
        return s;
    }
}
