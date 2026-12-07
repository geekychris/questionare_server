package com.example.questionnaire.respondent;

import com.example.questionnaire.lists.SuppressionService;
import com.example.questionnaire.model.RecipientToken;
import com.example.questionnaire.repository.CampaignRecipientRepository;
import com.example.questionnaire.repository.RecipientTokenRepository;
import com.example.questionnaire.security.RecipientTokens;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

import java.util.Optional;

/**
 * One-click unsubscribe, linked from every message and in its List-Unsubscribe header.
 * {@code GET /r/u/{token}} only shows a confirm page and changes nothing (mail scanners prefetch
 * links); {@code POST} records the opt-out for the address, for every campaign and list, and is
 * idempotent. The POST takes the form post of the confirm page and the RFC 8058 one-click post from
 * mail apps ({@code List-Unsubscribe=One-Click}); the secret token in the path is the credential.
 */
@RestController
public class UnsubscribeController {

    private final RecipientTokenRepository tokens;
    private final CampaignRecipientRepository recipients;
    private final SuppressionService suppressions;
    private final AbuseGuard guard;

    public UnsubscribeController(RecipientTokenRepository tokens, CampaignRecipientRepository recipients,
                                 SuppressionService suppressions, AbuseGuard guard) {
        this.tokens = tokens;
        this.recipients = recipients;
        this.suppressions = suppressions;
        this.guard = guard;
    }

    @GetMapping(value = "/r/u/{token}", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> confirm(@PathVariable String token, HttpServletRequest request) {
        if (email(token, request).isEmpty()) {
            return RespondentPages.html(HttpStatus.NOT_FOUND, RespondentPages.messagePage("Link not valid", "This unsubscribe link is not valid."));
        }
        String page = "<!doctype html><html lang=en><head><meta charset=utf-8>"
                + "<meta name=viewport content=\"width=device-width, initial-scale=1\"><meta name=referrer content=no-referrer>"
                + "<title>Unsubscribe</title><link rel=stylesheet href=\"/r/assets/respond.css\"></head><body><main>"
                + "<h1>Unsubscribe</h1><p>Stop all survey emails to this address?</p>"
                + "<form method=post action=\"/r/u/" + HtmlUtils.htmlEscape(token) + "\"><button type=submit>Yes, unsubscribe me</button></form>"
                + "</main></body></html>";
        return RespondentPages.html(HttpStatus.OK, page);
    }

    @PostMapping(value = "/r/u/{token}", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> unsubscribe(@PathVariable String token, HttpServletRequest request) {
        Optional<String> email = email(token, request);
        if (email.isEmpty()) {
            return RespondentPages.html(HttpStatus.NOT_FOUND, RespondentPages.messagePage("Link not valid", "This unsubscribe link is not valid."));
        }
        suppressions.add(email.get(), "unsubscribed", "unsubscribe-link");
        return RespondentPages.html(HttpStatus.OK, RespondentPages.messagePage("Unsubscribed",
                "You will not get any more survey emails at this address."));
    }

    private Optional<String> email(String token, HttpServletRequest request) {
        guard.checkGuessing(request);
        Optional<String> email = RecipientTokens.looksValid(token)
                ? tokens.findByTokenHashAndPurpose(RecipientTokens.hash(token), RecipientToken.Purpose.UNSUB)
                        .flatMap(t -> recipients.findById(t.getRecipientId())).map(r -> r.getEmail())
                : Optional.empty();
        if (email.isEmpty()) {
            guard.recordMiss(request);
        }
        return email;
    }
}
