package com.example.questionnaire.respondent;

import com.example.questionnaire.model.Campaign;
import com.example.questionnaire.model.MailDelivery;
import com.example.questionnaire.mail.MessageTemplates;
import com.example.questionnaire.webhook.WebhookService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Personal survey links, no account and no sign-in: the token in the path identifies one recipient
 * of one campaign and binds the answers to them (stored as {@code rcpt:<id>}, never an email).
 * <pre>
 * GET  /r/k/{token}            the survey page (HTML)
 * GET  /r/k/{token}/form       questions plus {resume: saved draft or earlier answers, rules}
 * PUT  /r/k/{token}/draft      save partial answers (JSON, header X-Respondent: 1)
 * POST /r/k/{token}/responses  submit (one per link; again only when the campaign allows edits)
 * GET  /r/k/{token}/thanks     the campaign's thank-you text
 * </pre>
 * Unknown or malformed token 404 (and counted against token guessing), closed or not yet open 410,
 * already answered 409. Nothing here logs the token.
 */
@RestController
public class RecipientRespondentController {

    private final RespondentService service;
    private final ObjectMapper json;
    private final WebhookService webhooks;
    private final AbuseGuard guard;

    public RecipientRespondentController(RespondentService service, ObjectMapper json, WebhookService webhooks, AbuseGuard guard) {
        this.service = service;
        this.json = json;
        this.webhooks = webhooks;
        this.guard = guard;
    }

    @GetMapping(value = "/r/k/{token}", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> page(@PathVariable String token, HttpServletRequest request) {
        String title;
        try {
            guarded(token, request);
            title = service.personalTitle(token);
        } catch (ResponseStatusException e) {
            return RespondentPages.html(HttpStatus.valueOf(e.getStatusCode().value()), RespondentPages.errorPage(e.getStatusCode().value()));
        } catch (AbuseGuard.TooManyRequests e) {
            return RespondentPages.html(HttpStatus.TOO_MANY_REQUESTS, RespondentPages.errorPage(429));
        }
        return RespondentPages.html(HttpStatus.OK, RespondentPages.surveyPage(title, "data-base", "/r/k/" + token));
    }

    @GetMapping(value = "/r/k/{token}/form", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JsonNode> form(@PathVariable String token, HttpServletRequest request) {
        guarded(token, request);
        RespondentService.PersonalView v = service.personalView(token);
        ObjectNode out = json.valueToTree(v.form());
        ObjectNode resume = out.putObject("resume");
        resume.put("submitted", v.submitted());
        resume.put("allowEdit", v.allowEdit());
        resume.put("closesAt", v.closesAt() == null ? null : v.closesAt().toString());
        try {
            if (v.submittedAnswers() != null) {
                resume.set("answers", json.valueToTree(v.submittedAnswers()));
            } else if (v.draftJson() != null) {
                resume.set("answers", json.readTree(v.draftJson()).get("answers"));
            }
        } catch (JsonProcessingException e) {
            // an unreadable draft is ignored
        }
        out.set("thankYou", thankYou(service.openPersonal(token).campaign()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(out);
    }

    @PutMapping("/r/k/{token}/draft")
    public ResponseEntity<Map<String, String>> draft(@PathVariable String token, HttpServletRequest request) throws IOException {
        guarded(token, request);
        service.saveDraft(token, body(request));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("status", "saved"));
    }

    @PostMapping("/r/k/{token}/responses")
    public ResponseEntity<Map<String, Object>> submit(@PathVariable String token, HttpServletRequest request) throws IOException {
        guarded(token, request);
        Submission submission = body(request);
        RespondentService.PersonalStored stored = service.submitPersonal(token, submission);
        Campaign c = service.openPersonal(token).campaign();
        if (stored.first()) {
            // Committed: queue the campaign's webhook (no respondent details: the link is the identity).
            WebhookService.safely("response for campaign " + stored.campaignId(),
                    () -> webhooks.responseRecorded(stored.campaignId(), stored.submissionId(), null));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", stored.first() ? "recorded" : "updated");
        out.put("thankYou", json.convertValue(thankYou(c), Map.class));
        return ResponseEntity.status(stored.first() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore()).body(out);
    }

    @GetMapping(value = "/r/k/{token}/thanks", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JsonNode> thanks(@PathVariable String token, HttpServletRequest request) {
        RespondentService.Personal p = guarded(token, request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(thankYou(p.campaign()));
    }

    /** Opens the link; unknown tokens count against the caller's guessing budget, which is checked first. */
    private RespondentService.Personal guarded(String token, HttpServletRequest request) {
        guard.checkGuessing(request);
        try {
            return service.openPersonal(token);
        } catch (ResponseStatusException e) {
            if (e.getStatusCode().value() == 404) {
                guard.recordMiss(request);
            }
            throw e;
        }
    }

    /** The thank-you text as data; the page sets it as text, never as HTML. */
    private ObjectNode thankYou(Campaign c) {
        ObjectNode n = json.createObjectNode();
        n.put("title", c.getThankYouTitle() == null || c.getThankYouTitle().isBlank() ? MessageTemplates.DEFAULT_THANK_YOU_TITLE : c.getThankYouTitle());
        n.put("body", c.getThankYouBody() == null || c.getThankYouBody().isBlank() ? MessageTemplates.DEFAULT_THANK_YOU_BODY : c.getThankYouBody());
        return n;
    }

    /** Same CSRF rule as the open link: JSON content type plus the custom header, which a cross-site page cannot send. */
    private Submission body(HttpServletRequest request) throws IOException {
        if (!"1".equals(request.getHeader("X-Respondent"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "missing X-Respondent header");
        }
        MediaType type;
        try {
            type = MediaType.parseMediaType(String.valueOf(request.getContentType()));
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "application/json required");
        }
        if (!MediaType.APPLICATION_JSON.includes(type)) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "application/json required");
        }
        byte[] raw;
        try (InputStream in = request.getInputStream()) {
            raw = in.readNBytes(RespondentController.MAX_BODY + 1);
        }
        if (raw.length > RespondentController.MAX_BODY) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "body too large");
        }
        try {
            return json.readValue(raw, Submission.class);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "malformed JSON");
        }
    }
}
