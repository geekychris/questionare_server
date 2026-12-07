package com.example.questionnaire.model;

import jakarta.persistence.*;

import java.time.LocalDateTime;

/**
 * A personal link's token, stored only as a SHA-256 hash (hex). A recipient may hold several live
 * tokens (one per email sent), so a reminder never breaks the link in the invite.
 */
@Entity
@Table(name = "recipient_tokens",
        indexes = @Index(name = "ix_recipient_token_recipient", columnList = "recipient_id"))
public class RecipientToken {

    public enum Purpose { SURVEY, UNSUB }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "recipient_id", nullable = false)
    private Long recipientId;

    @Column(name = "token_hash", nullable = false, unique = true, length = 64, columnDefinition = "char(64)")
    private String tokenHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private Purpose purpose;

    @Column(name = "issued_at", nullable = false)
    private LocalDateTime issuedAt = LocalDateTime.now();

    protected RecipientToken() { }

    public RecipientToken(Long recipientId, String tokenHash, Purpose purpose) {
        this.recipientId = recipientId;
        this.tokenHash = tokenHash;
        this.purpose = purpose;
    }

    public Long getId() { return id; }
    public Long getRecipientId() { return recipientId; }
    public String getTokenHash() { return tokenHash; }
    public Purpose getPurpose() { return purpose; }
    public LocalDateTime getIssuedAt() { return issuedAt; }
}
