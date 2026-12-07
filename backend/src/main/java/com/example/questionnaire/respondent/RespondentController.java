package com.example.questionnaire.respondent;

import com.example.questionnaire.model.Campaign;
import com.example.questionnaire.security.CurrentUser;
import com.example.questionnaire.webhook.WebhookService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The whole respondent surface, all under {@code /r/} (the proxy serves only {@code /r/} without
 * sign-in). Nothing here reveals other campaigns, results or admin data.
 * <pre>
 * GET  /r/{token}             the survey page (HTML)
 * GET  /r/{token}/form        the questions (JSON)
 * POST /r/{token}/responses   submit answers (JSON; needs header X-Respondent: 1)
 * GET  /r/assets/{file}       the page's script and stylesheet
 * </pre>
 * Unknown token → 404, closed campaign → 410. A {@code requireLogin} campaign needs a signed-in
 * user with any questionnaire role (the page redirects to the login, the JSON calls answer 401).
 */
@RestController
public class RespondentController {

    static final int MAX_BODY = 64 * 1024;
    static final String DONE_COOKIE = "qr_done";
    private static final Set<String> ASSETS = Set.of("respond.js", "respondCore.js", "respond.css", "render.js", "showif.js");

    private final RespondentService service;
    private final ObjectMapper json;
    private final WebhookService webhooks;
    private final AbuseGuard guard;
    private final BotCheck botCheck;

    public RespondentController(RespondentService service, ObjectMapper json, WebhookService webhooks,
                                AbuseGuard guard, BotCheck botCheck) {
        this.service = service;
        this.json = json;
        this.webhooks = webhooks;
        this.guard = guard;
        this.botCheck = botCheck;
    }

    @GetMapping(value = "/r/{token}", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> page(@PathVariable String token, Authentication auth, HttpServletRequest request) {
        Campaign c;
        try {
            c = service.open(token);
        } catch (ResponseStatusException e) {
            return RespondentPages.html(HttpStatus.valueOf(e.getStatusCode().value()), RespondentPages.errorPage(e.getStatusCode().value()));
        }
        guard.load(request, c.getId());
        requireLoginIfNeeded(c, auth);
        String title = service.form(token).title();
        return RespondentPages.html(HttpStatus.OK, RespondentPages.surveyPage(title, "data-token", token));
    }

    @GetMapping(value = "/r/{token}/form", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JsonNode> form(@PathVariable String token, Authentication auth, HttpServletRequest request) {
        Campaign c = service.open(token);
        guard.load(request, c.getId());
        requireLoginIfNeeded(c, auth);
        ObjectNode form = json.valueToTree(service.form(token));
        if (botCheck.enabled()) {
            form.put("stamp", botCheck.stamp(c.getId()));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(form);
    }

    @PostMapping("/r/{token}/responses")
    public ResponseEntity<Map<String, String>> submit(@PathVariable String token, Authentication auth,
                                                      HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        // CSRF: this endpoint is exempt from the token check; a cross-site page can send neither a
        // JSON content type nor a custom header without a CORS preflight (and no CORS is allowed).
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
        if (request.getContentLengthLong() > MAX_BODY) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "body too large");
        }
        Campaign c = service.open(token);
        guard.submit(request, c.getId());
        requireLoginIfNeeded(c, auth);

        byte[] raw;
        try (InputStream in = request.getInputStream()) {
            raw = in.readNBytes(MAX_BODY + 1);
        }
        if (raw.length > MAX_BODY) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "body too large");
        }
        Submission submission;
        try {
            submission = json.readValue(raw, Submission.class);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "malformed JSON");
        }

        // Bot check: same answer as a validation failure, so a bot learns nothing about which check failed.
        if (!botCheck.accept(c.getId(), submission == null ? null : submission.stamp(), submission == null ? null : submission.website())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "the answers could not be accepted; please reload the page and try again");
        }
        String respondentId;
        if (c.isRequireLogin()) {
            // One response per signed-in user.
            respondentId = "user:" + CurrentUser.from(auth).id();
        } else {
            // Anonymous: nothing about the browser or user is stored; a cookie scoped to this link
            // only discourages accidental double submissions.
            if (hasDoneCookie(request)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "already answered from this browser");
            }
            respondentId = "anon:" + UUID.randomUUID();
        }
        RespondentService.Stored stored = service.submit(token, submission, respondentId);
        // Committed: queue the campaign's webhook (if any). Sending happens on another thread, and
        // a failure here is logged, never shown to the respondent.
        Map<String, Object> respondent = c.isRequireLogin() ? respondentInfo(auth) : null;
        WebhookService.safely("response for campaign " + c.getId(),
                () -> webhooks.responseRecorded(c.getId(), stored.submissionId(), respondent));
        if (!c.isRequireLogin()) {
            Cookie done = new Cookie(DONE_COOKIE, "1");
            done.setPath("/r/" + token);
            done.setHttpOnly(true);
            done.setSecure(request.isSecure());
            done.setMaxAge((int) Duration.ofDays(365).toSeconds());
            done.setAttribute("SameSite", "Strict");
            response.addCookie(done);
        }
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(Map.of("status", "recorded"));
    }

    @GetMapping("/r/assets/{file}")
    public ResponseEntity<byte[]> asset(@PathVariable String file) throws IOException {
        if (!ASSETS.contains(file)) {
            return ResponseEntity.notFound().build();
        }
        byte[] body;
        try (InputStream in = new ClassPathResource("respondent/" + file).getInputStream()) {
            body = in.readAllBytes();
        }
        MediaType type = file.endsWith(".js") ? MediaType.valueOf("text/javascript;charset=UTF-8")
                : MediaType.valueOf("text/css;charset=UTF-8");
        return ResponseEntity.ok().contentType(type)
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(10)).cachePublic())
                .body(body);
    }

    /** Who answered a requireLogin campaign, for its webhook: {id, name, email}. */
    private static Map<String, Object> respondentInfo(Authentication auth) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        CurrentUser u = CurrentUser.from(auth);
        m.put("name", u == null ? null : u.name());
        m.put("email", auth != null && auth.getPrincipal() instanceof OidcUser o ? o.getEmail() : null);
        return m;
    }

    /** Anonymous access to a requireLogin campaign starts the login (page) or answers 401 (JSON). */
    private static void requireLoginIfNeeded(Campaign c, Authentication auth) {
        if (c.isRequireLogin() && CurrentUser.from(auth) == null) {
            throw new InsufficientAuthenticationException("This survey requires sign-in");
        }
        if (c.isRequireLogin() && CurrentUser.from(auth).roles().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "no questionnaire role");
        }
    }

    private static boolean hasDoneCookie(HttpServletRequest request) {
        if (request.getCookies() == null) {
            return false;
        }
        for (Cookie k : request.getCookies()) {
            if (DONE_COOKIE.equals(k.getName())) {
                return true;
            }
        }
        return false;
    }
}
