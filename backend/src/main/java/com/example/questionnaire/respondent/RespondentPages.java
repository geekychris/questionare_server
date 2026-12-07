package com.example.questionnaire.respondent;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;

/** The small HTML shells of the respondent surface; pages carry tokens in the path, so none is cached or leaks a referrer. */
final class RespondentPages {

    static final String CSP = "default-src 'none'; script-src 'self'; style-src 'self'; "
            + "connect-src 'self'; img-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'";

    private RespondentPages() {
    }

    /** The survey page; {@code attr}/{@code value} become a data attribute the script reads its endpoint from. */
    static String surveyPage(String title, String attr, String value) {
        return "<!doctype html><html lang=en><head><meta charset=utf-8>"
                + "<meta name=viewport content=\"width=device-width, initial-scale=1\">"
                + "<meta name=referrer content=no-referrer>"
                + "<title>" + HtmlUtils.htmlEscape(title) + "</title>"
                + "<link rel=stylesheet href=\"/r/assets/respond.css\"></head><body>"
                + "<main id=app " + attr + "=\"" + HtmlUtils.htmlEscape(value) + "\">"
                + "<h1>" + HtmlUtils.htmlEscape(title) + "</h1><p>Loading…</p></main>"
                + "<noscript>This survey needs JavaScript.</noscript>"
                + "<script type=module src=\"/r/assets/respond.js\"></script></body></html>";
    }

    static String messagePage(String heading, String message) {
        return "<!doctype html><html lang=en><head><meta charset=utf-8>"
                + "<meta name=viewport content=\"width=device-width, initial-scale=1\">"
                + "<meta name=referrer content=no-referrer>"
                + "<title>Survey</title><link rel=stylesheet href=\"/r/assets/respond.css\"></head>"
                + "<body><main><h1>" + HtmlUtils.htmlEscape(heading) + "</h1><p>" + HtmlUtils.htmlEscape(message) + "</p></main></body></html>";
    }

    static String errorPage(int status) {
        String msg = status == 410 ? "This survey is closed and no longer accepts answers."
                : status == 429 ? "Too many requests. Please try again in a little while."
                : "This survey link is not valid.";
        return messagePage("Survey unavailable", msg);
    }

    static ResponseEntity<String> html(HttpStatus status, String body) {
        return ResponseEntity.status(status)
                .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                .cacheControl(CacheControl.noStore())
                .header("Content-Security-Policy", CSP)
                .header("Referrer-Policy", "no-referrer")
                .body(body);
    }
}
