package com.example.questionnaire.repository;

import com.example.questionnaire.model.CampaignRecipient;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface CampaignRecipientRepository extends JpaRepository<CampaignRecipient, Long> {
    List<CampaignRecipient> findByCampaignIdOrderById(Long campaignId);

    List<CampaignRecipient> findByCampaignIdAndStatusOrderById(Long campaignId, CampaignRecipient.Status status, Pageable page);

    List<CampaignRecipient> findByCampaignIdOrderById(Long campaignId, Pageable page);

    List<CampaignRecipient> findByCampaignIdAndStatusInOrderById(Long campaignId, Collection<CampaignRecipient.Status> status);

    Optional<CampaignRecipient> findByCampaignIdAndEmail(Long campaignId, String email);

    List<CampaignRecipient> findByEmail(String email);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from CampaignRecipient r where r.id = :id")
    Optional<CampaignRecipient> findLockedById(@Param("id") Long id);

    long countByCampaignId(Long campaignId);

    long countByCampaignIdAndStatus(Long campaignId, CampaignRecipient.Status status);

    @Modifying
    @Query("delete from CampaignRecipient r where r.campaignId = :campaignId")
    int deleteByCampaignId(@Param("campaignId") Long campaignId);
}
