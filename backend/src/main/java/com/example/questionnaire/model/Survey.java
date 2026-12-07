package com.example.questionnaire.model;

import jakarta.persistence.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * A survey definition: a title plus a series of versions. A published version is immutable;
 * editing a published survey creates a new draft version. {@link Campaign}s send one published
 * version to people.
 */
@Entity
@Table(name = "surveys")
public class Survey {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Short stable snake_case key, used in exports and webhooks. */
    @Column(name = "survey_key", length = 64)
    private String key;

    @Column(nullable = false)
    private String title;

    @Column(length = 1000)
    private String description;

    @Column(name = "owner_sub", length = 128)
    private String ownerSub;

    @Column(name = "owner_name", length = 128)
    private String ownerName;

    @Column(name = "created_at")
    private LocalDateTime createdAt = LocalDateTime.now();

    @OneToMany(mappedBy = "survey", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("versionNo ASC")
    private List<SurveyVersion> versions = new ArrayList<>();

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getKey() { return key; }
    public void setKey(String key) { this.key = key; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getOwnerSub() { return ownerSub; }
    public void setOwnerSub(String ownerSub) { this.ownerSub = ownerSub; }
    public String getOwnerName() { return ownerName; }
    public void setOwnerName(String ownerName) { this.ownerName = ownerName; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public List<SurveyVersion> getVersions() { return versions; }
    public void setVersions(List<SurveyVersion> versions) { this.versions = versions; }

    public SurveyVersion draft() {
        return versions.stream().filter(v -> !v.isPublished()).reduce((a, b) -> b).orElse(null);
    }

    public SurveyVersion latestPublished() {
        return versions.stream().filter(SurveyVersion::isPublished).reduce((a, b) -> b).orElse(null);
    }

    public SurveyVersion version(int no) {
        return versions.stream().filter(v -> v.getVersionNo() == no).findFirst().orElse(null);
    }

    public SurveyVersion latest() {
        return versions.isEmpty() ? null : versions.get(versions.size() - 1);
    }
}
