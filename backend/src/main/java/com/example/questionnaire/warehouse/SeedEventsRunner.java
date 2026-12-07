package com.example.questionnaire.warehouse;

import com.example.questionnaire.events.EventOutbox;
import com.example.questionnaire.events.EventOutboxRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Demo helper ({@code --seed-events=<file.jsonl>}, docs/examples/warehouse/seed.sh): puts the CloudEvents of
 * a JSONL file into the outbox (skipping event ids already there) and runs the real sink once; with {@code --seed-exit} the
 * application then exits (0 when the pass completed). Does nothing without the flag.
 */
@Component
public class SeedEventsRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SeedEventsRunner.class);

    private final EventOutboxRepository outbox;
    private final ObjectMapper json;
    private final WarehouseScheduler scheduler;
    private final ApplicationContext context;

    public SeedEventsRunner(EventOutboxRepository outbox, ObjectMapper json, WarehouseScheduler scheduler, ApplicationContext context) {
        this.outbox = outbox;
        this.json = json;
        this.scheduler = scheduler;
        this.context = context;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        if (!args.containsOption("seed-events")) {
            return;
        }
        int added = load(Path.of(args.getOptionValues("seed-events").get(0)));
        log.info("seed events: {} added to the outbox", added);
        boolean loaded = scheduler.runNow();
        log.info("seed events: sink pass {}", loaded ? "completed" : "did not run (is WAREHOUSE_TRINO_URL set and Trino up?)");
        if (args.containsOption("seed-exit")) {
            System.exit(SpringApplication.exit(context, () -> loaded ? 0 : 1));
        }
    }

    int load(Path file) throws IOException {
        int added = 0;
        for (String line : Files.readAllLines(file)) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode env = json.readTree(line);
            String id = env.get("id").asText();
            if (outbox.existsByEventId(id)) {
                continue;
            }
            JsonNode data = env.get("data");
            EventOutbox e = new EventOutbox();
            e.setEventId(id);
            e.setType(env.get("type").asText());
            e.setSubject(env.get("subject").asText());
            e.setCampaignId(data.get("campaignId").asLong());
            e.setSubmissionId(data.get("responseId").asText());
            e.setRevision(data.path("revision").asInt(1));
            e.setPayload(line);
            e.setStatus(EventOutbox.Status.UNPUBLISHED);
            outbox.save(e);
            added++;
        }
        return added;
    }
}
