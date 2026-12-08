package com.example.questionnaire.labelhive;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface LabelingItemRepository extends JpaRepository<LabelingItem, Long> {
    List<LabelingItem> findByRunId(Long runId);
}
