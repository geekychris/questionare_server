package com.example.questionnaire.events;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Chooses the publisher: Kafka when a bootstrap is set, else the HTTP ingress, else none (rows stay UNPUBLISHED). */
@Configuration
public class EventConfig {

    @Bean
    public EventPublisher eventPublisher(EventProperties props, ObjectMapper json) {
        if (!props.isEnabled()) {
            return EventPublisher.NONE;
        }
        if (!props.getKafkaBootstrap().isEmpty()) {
            return KafkaCloudEventPublisher.create(props, json);
        }
        if (!props.getUrl().isEmpty()) {
            return new HttpCloudEventPublisher(props.getUrl(), props.getTokenFile(), props.getTimeoutMillis());
        }
        return EventPublisher.NONE;
    }
}
