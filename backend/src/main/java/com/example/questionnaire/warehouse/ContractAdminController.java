package com.example.questionnaire.warehouse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.Map;

/** Admin access to the data contract: read it, publish it to Data Steward (also at startup with --publish-contract). */
@RestController
public class ContractAdminController implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ContractAdminController.class);

    private final DataStewardPublisher publisher;
    private final com.example.questionnaire.events.EventProperties events;

    public ContractAdminController(DataStewardPublisher publisher, com.example.questionnaire.events.EventProperties events) {
        this.publisher = publisher;
        this.events = events;
    }

    @GetMapping("/api/admin/contract")
    public Map<String, Object> contract() {
        return ResponseContract.schema(events.getDataschema());
    }

    @PostMapping("/api/admin/contract/publish")
    public Map<String, Object> publish() {
        if (!publisher.configured()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Data Steward is not configured (DATASTEWARD_URL, DATASTEWARD_TOKEN_FILE)");
        }
        try {
            DataStewardPublisher.Result r = publisher.publish(events.getDataschema());
            if (!r.ok()) {
                // Surfaced to the caller; nothing else is affected.
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Data Steward answered " + r.status() + ": " + abbreviate(r.body()));
            }
            return Map.of("published", true, "project", publisher.getProject(), "status", r.status());
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Data Steward could not be reached: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "interrupted");
        }
    }

    /** {@code --publish-contract}: publish once at startup; a failure is logged, never fatal. */
    @Override
    public void run(ApplicationArguments args) {
        if (!args.containsOption("publish-contract")) {
            return;
        }
        try {
            log.info("data contract published: {}", publish());
        } catch (RuntimeException e) {
            log.warn("data contract not published: {}", e.getMessage());
        }
    }

    private static String abbreviate(String s) {
        return s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }
}
