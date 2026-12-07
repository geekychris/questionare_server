package com.example.questionnaire.model;

import jakarta.persistence.*;

import java.time.LocalDateTime;

/** An address that must never be emailed again (opt-out), honoured by every send path and every list. */
@Entity
@Table(name = "email_suppressions",
        uniqueConstraints = @UniqueConstraint(name = "uk_email_suppression_email", columnNames = "email"))
public class EmailSuppression {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Lower-case. */
    @Column(nullable = false, length = 254)
    private String email;

    @Column(length = 64)
    private String reason;

    /** unsubscribe-link, author, bounce. */
    @Column(length = 32)
    private String source;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    protected EmailSuppression() { }

    public EmailSuppression(String email, String reason, String source) {
        this.email = email;
        this.reason = reason;
        this.source = source;
    }

    public Long getId() { return id; }
    public String getEmail() { return email; }
    public String getReason() { return reason; }
    public String getSource() { return source; }
    public LocalDateTime getCreatedAt() { return createdAt; }
}
