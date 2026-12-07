package com.example.questionnaire.events;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

/**
 * Publishes to Kafka in CloudEvents binary mode: the record value is the event's {@code data} JSON, the
 * attributes travel as {@code ce_*} headers, the key is the campaign id (so one campaign stays ordered
 * within a partition). {@code acks=all} with idempotence on.
 */
public class KafkaCloudEventPublisher implements EventPublisher {

    private final Producer<String, String> producer;
    private final String topic;
    private final ObjectMapper json;
    private final long timeoutMillis;

    public KafkaCloudEventPublisher(Producer<String, String> producer, String topic, ObjectMapper json, long timeoutMillis) {
        this.producer = producer;
        this.topic = topic;
        this.json = json;
        this.timeoutMillis = timeoutMillis;
    }

    public static Properties producerConfig(String bootstrap, int timeoutMillis) {
        Properties p = new Properties();
        p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        p.put(ProducerConfig.ACKS_CONFIG, "all");
        p.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true");
        p.put(ProducerConfig.CLIENT_ID_CONFIG, "questionnaire-events");
        p.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, String.valueOf(timeoutMillis));
        p.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, String.valueOf(timeoutMillis));
        p.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, String.valueOf(timeoutMillis));
        return p;
    }

    public static KafkaCloudEventPublisher create(EventProperties props, ObjectMapper json) {
        return new KafkaCloudEventPublisher(new KafkaProducer<>(producerConfig(props.getKafkaBootstrap(), props.getKafkaSendTimeoutMillis())),
                props.getKafkaTopic(), json, props.getKafkaSendTimeoutMillis());
    }

    @Override
    public void publish(EventOutbox e) throws Exception {
        JsonNode env = json.readTree(e.getPayload());
        ProducerRecord<String, String> rec = new ProducerRecord<>(topic, String.valueOf(e.getCampaignId()), env.get("data").toString());
        for (String attr : new String[]{"specversion", "id", "type", "source", "subject", "time", "dataschema"}) {
            if (env.hasNonNull(attr)) {
                rec.headers().add("ce_" + attr, env.get(attr).asText().getBytes(StandardCharsets.UTF_8));
            }
        }
        rec.headers().add("content-type", "application/json".getBytes(StandardCharsets.UTF_8));
        producer.send(rec).get(timeoutMillis, TimeUnit.MILLISECONDS);
    }

    static Map<String, String> headers(ProducerRecord<String, String> r) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        r.headers().forEach(h -> out.put(h.key(), new String(h.value(), StandardCharsets.UTF_8)));
        return out;
    }
}
