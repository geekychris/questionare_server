package com.example.questionnaire.model;

import jakarta.persistence.*;

import java.time.Instant;

/** What the app knows about someone who has signed in: created on the first sign-in, refreshed on later ones. */
@Entity
@Table(name = "user_profiles")
public class UserProfile {
    /** The OIDC {@code sub}, or {@code local:<account id>}. */
    @Id
    @Column(length = 128)
    private String sub;

    @Column(name = "preferred_username", length = 128)
    private String preferredUsername;

    @Column(length = 254)
    private String email;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "last_login_at", nullable = false)
    private Instant lastLoginAt = Instant.now();

    protected UserProfile() { }

    public UserProfile(String sub) {
        this.sub = sub;
    }

    public String getSub() { return sub; }
    public String getPreferredUsername() { return preferredUsername; }
    public void setPreferredUsername(String preferredUsername) { this.preferredUsername = preferredUsername; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getLastLoginAt() { return lastLoginAt; }
    public void setLastLoginAt(Instant lastLoginAt) { this.lastLoginAt = lastLoginAt; }
}
