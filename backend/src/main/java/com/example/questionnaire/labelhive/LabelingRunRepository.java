package com.example.questionnaire.labelhive;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface LabelingRunRepository extends JpaRepository<LabelingRun, Long> {
    List<LabelingRun> findByCampaignIdOrderByIdDesc(Long campaignId);

    List<LabelingRun> findByCampaignIdAndQuestion(Long campaignId, String question);

    List<LabelingRun> findByStateIn(Collection<LabelingRun.State> states);
}
