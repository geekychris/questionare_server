package com.example.questionnaire.events;

import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Admin-only operations on the event outbox (SecurityConfig: /api/admin/** needs ROLE_ADMIN). */
@RestController
public class EventAdminController {

    private static final int PAGE = 200;

    private final EventOutboxRepository outbox;
    private final OutboxService service;
    private final EventDispatcher dispatcher;
    private final Pseudonymizer pseudonyms;

    public EventAdminController(EventOutboxRepository outbox, OutboxService service, EventDispatcher dispatcher,
                                Pseudonymizer pseudonyms) {
        this.outbox = outbox;
        this.service = service;
        this.dispatcher = dispatcher;
        this.pseudonyms = pseudonyms;
    }

    @GetMapping("/api/admin/events/status")
    public Map<String, Object> status() {
        Map<String, Object> s = new LinkedHashMap<>(dispatcher.status());
        s.put("buildFailures", service.buildFailures());
        return s;
    }

    /** Enqueues events for stored responses that have none. Deterministic ids make a second run a no-op. */
    @PostMapping("/api/admin/events/backfill")
    public Map<String, Object> backfill() {
        if (!pseudonyms.configured()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "set WAREHOUSE_PSEUDONYM_SALT before creating events");
        }
        int created = 0;
        String after = ""; // cursor on the submission id: a page that cannot be recorded never blocks later ones
        while (true) {
            List<String> ids = outbox.submissionsWithoutEvent(after, PageRequest.of(0, PAGE));
            if (ids.isEmpty()) {
                break;
            }
            for (String id : ids) {
                if (service.backfill(id)) {
                    created++;
                }
            }
            after = ids.get(ids.size() - 1);
        }
        return Map.of("created", created);
    }

    /** Puts FAILED events back in the queue. */
    @PostMapping("/api/admin/events/requeue")
    @org.springframework.transaction.annotation.Transactional
    public Map<String, Object> requeue() {
        return Map.of("requeued", outbox.requeueFailed());
    }
}
