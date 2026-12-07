package com.example.questionnaire.controller;

import com.example.questionnaire.dto.CampaignDTO;
import com.example.questionnaire.mail.MailException;
import com.example.questionnaire.model.MailDelivery;
import com.example.questionnaire.security.CurrentUser;
import com.example.questionnaire.service.CampaignRecipientService;
import com.example.questionnaire.service.CampaignService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A campaign's recipients, messages, sending, delivery log and tracking (owner or admin; any other
 * caller gets the same 404 as for a campaign they can't see). The recipient data is personal data:
 * nothing here is reachable without sign-in, and exports and webhooks never carry it.
 */
@RestController
@RequestMapping("/api/campaigns/{id}")
public class CampaignRecipientController {

    private final CampaignRecipientService service;
    private final CampaignService campaigns;

    public CampaignRecipientController(CampaignRecipientService service, CampaignService campaigns) {
        this.service = service;
        this.campaigns = campaigns;
    }

    public record SyncRequest(List<Long> listIds) { }

    public record SendRequest(String kind, Boolean onlyNew) { }

    /** Messages and link options (see CampaignDTO): a null field is unchanged, "" resets a text to its default. */
    @PutMapping("/messages")
    public CampaignDTO messages(@PathVariable Long id, @RequestBody CampaignDTO dto, Authentication auth) {
        return campaigns.updateMessages(id, dto, CurrentUser.from(auth));
    }

    /** Adds the members of the lists to the campaign's recipients (never removes anyone). */
    @PostMapping("/recipients/sync")
    public CampaignRecipientService.SyncResult sync(@PathVariable Long id, @RequestBody SyncRequest req, Authentication auth) {
        return service.sync(id, req.listIds(), CurrentUser.from(auth));
    }

    @GetMapping("/recipients")
    public List<CampaignRecipientService.RecipientView> recipients(@PathVariable Long id, @RequestParam(required = false) String status,
                                                                   @RequestParam(defaultValue = "0") int page,
                                                                   @RequestParam(defaultValue = "100") int size, Authentication auth) {
        return service.list(id, status, page, size, CurrentUser.from(auth));
    }

    /** Queues invite or reminder emails; the delivery worker sends them (202). */
    @PostMapping("/send")
    public ResponseEntity<Map<String, Integer>> send(@PathVariable Long id, @RequestBody SendRequest req,
                                                     HttpServletRequest http, Authentication auth) {
        MailDelivery.Kind kind;
        try {
            kind = MailDelivery.Kind.valueOf(String.valueOf(req.kind()).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "kind is invite or reminder");
        }
        String origin = ServletUriComponentsBuilder.fromContextPath(http).build().toUriString();
        Map<String, Integer> out = service.send(id, kind, req.onlyNew() == null || req.onlyNew(), origin, CurrentUser.from(auth));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(out);
    }

    @GetMapping("/deliveries")
    public List<CampaignRecipientService.DeliveryView> deliveries(@PathVariable Long id,
                                                                  @RequestParam(defaultValue = "200") int limit, Authentication auth) {
        return service.deliveries(id, limit, CurrentUser.from(auth));
    }

    @GetMapping("/tracking")
    public CampaignRecipientService.Tracking tracking(@PathVariable Long id, Authentication auth) {
        return service.tracking(id, CurrentUser.from(auth));
    }

    /** Fresh personal links as CSV (name,email,link), to send from your own mailer. */
    @PostMapping("/links")
    public ResponseEntity<String> links(@PathVariable Long id, HttpServletRequest http, Authentication auth) {
        String origin = ServletUriComponentsBuilder.fromContextPath(http).build().toUriString();
        String csv = service.links(id, origin, CurrentUser.from(auth));
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8))
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"personal-links-" + id + ".csv\"")
                .body(csv);
    }

    @ExceptionHandler(MailException.class)
    public ResponseEntity<Map<String, String>> mail(MailException e) {
        HttpStatus s = switch (e.getKind()) {
            case NOT_CONFIGURED -> HttpStatus.SERVICE_UNAVAILABLE;
            case RATE_LIMITED -> HttpStatus.TOO_MANY_REQUESTS;
            case FAILED -> HttpStatus.BAD_GATEWAY;
            default -> HttpStatus.BAD_REQUEST;
        };
        return ResponseEntity.status(s).body(Map.of("message", e.getMessage()));
    }
}
