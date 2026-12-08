package com.example.questionnaire.labelhive;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface ResponseLabelRepository extends JpaRepository<ResponseLabel, Long> {
    List<ResponseLabel> findByRunId(Long runId);

    List<ResponseLabel> findByCampaignId(Long campaignId);

    List<ResponseLabel> findBySubmissionIdIn(Collection<String> submissionIds);

    List<ResponseLabel> findByWarehouseSyncedAtIsNullOrderByIdAsc(Pageable page);
}
