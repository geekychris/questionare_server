package com.example.questionnaire.survey;

import com.example.questionnaire.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Survey builder API (roles admin/creator; see SecurityConfig). State-changing calls need the CSRF
 * token from {@code GET /api/csrf}, or an API token. Validation failures are 400 with
 * {@code {message, errors: [{path, message}]}}.
 */
@RestController
@RequestMapping("/api/surveys")
public class SurveyController {

    private final SurveyService service;
    private final TemplateCatalog templates;

    public SurveyController(SurveyService service, TemplateCatalog templates) {
        this.service = service;
        this.templates = templates;
    }

    public record CreateRequest(String title, String template) {
    }

    @GetMapping
    public List<SurveyService.Summary> list(Authentication auth) {
        return service.list(CurrentUser.from(auth));
    }

    @GetMapping("/templates")
    public List<TemplateCatalog.Info> templates() {
        return templates.list();
    }

    @GetMapping("/templates/{name}")
    public ResponseEntity<SurveyDocument> template(@PathVariable String name) {
        SurveyDocument d = templates.load(name);
        return d == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(d);
    }

    @PostMapping
    public ResponseEntity<SurveyDocument> create(@RequestBody CreateRequest req, Authentication auth) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(service.create(req == null ? null : req.title(), req == null ? null : req.template(), CurrentUser.from(auth)));
    }

    /** The draft if there is one, else the latest version; {@code ?version=n} picks one. */
    @GetMapping("/{id}")
    public SurveyDocument get(@PathVariable Long id, @RequestParam(required = false) Integer version, Authentication auth) {
        return service.get(id, version, CurrentUser.from(auth));
    }

    @PutMapping("/{id}/draft")
    public SurveyDocument saveDraft(@PathVariable Long id, @RequestBody SurveyDocument doc, Authentication auth) {
        return service.saveDraft(id, doc, CurrentUser.from(auth));
    }

    @PostMapping("/{id}/publish")
    public SurveyDocument publish(@PathVariable Long id, Authentication auth) {
        return service.publish(id, CurrentUser.from(auth));
    }

    /** Starts (or returns) the next draft version of a published survey. */
    @PostMapping("/{id}/versions")
    public SurveyDocument newVersion(@PathVariable Long id, Authentication auth) {
        return service.newVersion(id, CurrentUser.from(auth));
    }

    @PostMapping("/{id}/duplicate")
    public ResponseEntity<SurveyDocument> duplicate(@PathVariable Long id, Authentication auth) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.duplicate(id, CurrentUser.from(auth)));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id, Authentication auth) {
        service.delete(id, CurrentUser.from(auth));
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(SurveyValidationException.class)
    public ResponseEntity<Map<String, Object>> invalid(SurveyValidationException e) {
        return ResponseEntity.badRequest().body(Map.of("message", e.getMessage(), "errors", e.problems()));
    }
}
