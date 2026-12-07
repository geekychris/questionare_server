package com.example.questionnaire.events;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KafkaCloudEventPublisherTest {

    static EventOutbox row() {
        EventOutbox e = new EventOutbox();
        e.setEventId("0d1c1d6e-0000-5000-8000-000000000001");
        e.setCampaignId(42L);
        e.setSubmissionId("sub");
        e.setPayload("{\"specversion\":\"1.0\",\"id\":\"" + e.getEventId() + "\",\"type\":\"survey.response.submitted\",\"source\":\"/surveys/7\","
                + "\"subject\":\"sub\",\"dataschema\":\"https://x/1\",\"data\":{\"responseId\":\"sub\",\"campaignId\":42}}");
        return e;
    }

    @Test
    void theKeyIsTheCampaignIdTheHeadersAreCeAttributesAndTheValueIsTheData() throws Exception {
        MockProducer<String, String> mock = new MockProducer<>(true, new StringSerializer(), new StringSerializer());
        new KafkaCloudEventPublisher(mock, "survey.responses", new ObjectMapper(), 1000).publish(row());
        assertThat(mock.history()).hasSize(1);
        ProducerRecord<String, String> r = mock.history().get(0);
        assertThat(r.topic()).isEqualTo("survey.responses");
        assertThat(r.key()).isEqualTo("42");
        assertThat(r.value()).isEqualTo("{\"responseId\":\"sub\",\"campaignId\":42}");
        var h = KafkaCloudEventPublisher.headers(r);
        assertThat(h).containsEntry("ce_id", "0d1c1d6e-0000-5000-8000-000000000001").containsEntry("ce_type", "survey.response.submitted")
                .containsEntry("ce_source", "/surveys/7").containsEntry("ce_specversion", "1.0").containsEntry("ce_subject", "sub");
        assertThat(new String(r.headers().lastHeader("content-type").value(), StandardCharsets.UTF_8)).isEqualTo("application/json");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFailedSendSurfacesSoTheRowStaysPending() {
        Producer<String, String> producer = Mockito.mock(Producer.class);
        CompletableFuture<org.apache.kafka.clients.producer.RecordMetadata> failed = new CompletableFuture<>();
        failed.completeExceptionally(new TimeoutException("broker down"));
        Mockito.when(producer.send(Mockito.any())).thenReturn((Future) failed);
        assertThatThrownBy(() -> new KafkaCloudEventPublisher(producer, "t", new ObjectMapper(), 1000).publish(row()))
                .hasMessageContaining("broker down");
    }

    @Test
    void theProducerWaitsForAllReplicas() {
        var cfg = KafkaCloudEventPublisher.producerConfig("kafka:9092", 5000);
        assertThat(cfg.get(ProducerConfig.ACKS_CONFIG)).isEqualTo("all");
        assertThat(cfg.get(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG)).isEqualTo("true");
    }
}
