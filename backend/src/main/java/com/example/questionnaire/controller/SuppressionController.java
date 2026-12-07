package com.example.questionnaire.controller;

import com.example.questionnaire.lists.SuppressionService;
import com.example.questionnaire.mail.MailException;
import com.example.questionnaire.mail.MailService;
import com.example.questionnaire.model.EmailSuppression;
import com.example.questionnaire.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/**
 * The opt-out list. Any admin or creator may add an address (someone asked them to stop); only an
 * admin may list or remove entries, so an author cannot quietly re-subscribe a person who opted out.
 */
@RestController
@RequestMapping("/api/suppressions")
public class SuppressionController {

    private final SuppressionService service;

    public SuppressionController(SuppressionService service) {
        this.service = service;
    }

    public record AddRequest(String email, String reason) { }

    public record View(String email, String reason, String source, java.time.LocalDateTime createdAt) { }

    @GetMapping
    public List<View> all(Authentication auth) {
        requireAdmin(auth);
        return service.all().stream().map(s -> new View(s.getEmail(), s.getReason(), s.getSource(), s.getCreatedAt())).toList();
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> add(@RequestBody AddRequest req, Authentication auth) {
        CurrentUser u = CurrentUser.from(auth);
        if (u == null || !u.canManageCampaigns()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "admin or creator role required");
        }
        String email;
        try {
            email = MailService.checkAddress(req.email());
        } catch (MailException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        String reason = req.reason() == null ? null : req.reason().replaceAll("[\\p{Cntrl}]+", " ").trim();
        if (reason != null && reason.length() > 64) reason = reason.substring(0, 64);
        boolean created = service.add(email, reason, "author");
        return ResponseEntity.status(created ? HttpStatus.CREATED : HttpStatus.OK)
                .body(Map.of("email", SuppressionService.key(email), "created", created));
    }

    @DeleteMapping("/{email}")
    public ResponseEntity<Void> remove(@PathVariable String email, Authentication auth) {
        requireAdmin(auth);
        return service.remove(email) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    private static void requireAdmin(Authentication auth) {
        CurrentUser u = CurrentUser.from(auth);
        if (u == null || !u.isAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "admin role required");
        }
    }
}
