package com.example.questionnaire.model;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** A per-user local sign-in (standalone mode): its own username and BCrypt password hash. */
@Entity
@Table(name = "local_accounts",
        uniqueConstraints = @UniqueConstraint(name = "uk_local_account_username", columnNames = "username"))
public class LocalAccount {
    @Id
    @Column(length = 36)
    private String id = UUID.randomUUID().toString();

    /** Lower-case, so uniqueness is case-insensitive. */
    @Column(nullable = false, length = 64)
    private String username;

    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    /** Comma-separated app roles, upper-case (ADMIN, CREATOR, RESPONDENT). */
    @Column(nullable = false, length = 64)
    private String roles = "";

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    protected LocalAccount() { }

    public LocalAccount(String username, String passwordHash, List<String> roles) {
        this.username = username.trim().toLowerCase(Locale.ROOT);
        this.passwordHash = passwordHash;
        setRoleList(roles);
    }

    public List<String> roleList() {
        return roles.isBlank() ? List.of() : Arrays.asList(roles.split(","));
    }

    public void setRoleList(List<String> roles) {
        this.roles = String.join(",", roles.stream().map(r -> r.trim().toUpperCase(Locale.ROOT)).distinct().toList());
    }

    public String getId() { return id; }
    public String getUsername() { return username; }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public Instant getCreatedAt() { return createdAt; }
}
