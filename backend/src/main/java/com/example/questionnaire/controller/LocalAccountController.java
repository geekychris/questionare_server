package com.example.questionnaire.controller;

import com.example.questionnaire.model.LocalAccount;
import com.example.questionnaire.security.AuthModes;
import com.example.questionnaire.security.LocalAccountService;
import com.example.questionnaire.security.LocalUser;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;

/** Local accounts (standalone mode only): admin management under /api/local-accounts, own password under /api/me/password. */
@RestController
@Conditional(AuthModes.LocalOn.class)
public class LocalAccountController {

    public record AccountView(String id, String username, List<String> roles, boolean enabled, Instant createdAt) {
        static AccountView of(LocalAccount a) {
            return new AccountView(a.getId(), a.getUsername(),
                    a.roleList().stream().map(r -> r.toLowerCase(Locale.ROOT)).toList(), a.isEnabled(), a.getCreatedAt());
        }
    }

    public record CreateRequest(String username, String password, List<String> roles) { }

    public record UpdateRequest(List<String> roles, Boolean enabled) { }

    public record PasswordRequest(String password) { }

    public record ChangePasswordRequest(String currentPassword, String newPassword) { }

    private final LocalAccountService service;

    public LocalAccountController(LocalAccountService service) {
        this.service = service;
    }

    @GetMapping("/api/local-accounts")
    public List<AccountView> list() {
        return service.list().stream().map(AccountView::of).toList();
    }

    @PostMapping("/api/local-accounts")
    public ResponseEntity<AccountView> create(@RequestBody CreateRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(AccountView.of(service.create(r.username(), r.password(), r.roles())));
    }

    @PutMapping("/api/local-accounts/{id}")
    public AccountView update(@PathVariable String id, @RequestBody UpdateRequest r) {
        return AccountView.of(service.update(id, r.roles(), r.enabled()));
    }

    @PostMapping("/api/local-accounts/{id}/password")
    public ResponseEntity<Void> reset(@PathVariable String id, @RequestBody PasswordRequest r) {
        service.resetPassword(id, r.password());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/me/password")
    public ResponseEntity<Void> changeOwn(Authentication auth, @RequestBody ChangePasswordRequest r) {
        if (!(auth.getPrincipal() instanceof LocalUser u)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        service.changePassword(u.accountId(), r.currentPassword(), r.newPassword());
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> conflict(IllegalStateException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> notFound(NoSuchElementException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", e.getMessage()));
    }
}
