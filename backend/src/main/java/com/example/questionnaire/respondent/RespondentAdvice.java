package com.example.questionnaire.respondent;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/** 429 with Retry-After for the respondent controllers' rate limits. */
@RestControllerAdvice(assignableTypes = {RespondentController.class, RecipientRespondentController.class, UnsubscribeController.class})
public class RespondentAdvice {

    @ExceptionHandler(AbuseGuard.TooManyRequests.class)
    public ResponseEntity<Map<String, String>> tooMany(AbuseGuard.TooManyRequests e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(e.getRetryAfterSeconds()))
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(Map.of("message", e.getMessage()));
    }
}
