package com.example.questionnaire.repository;

import com.example.questionnaire.model.RecipientToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface RecipientTokenRepository extends JpaRepository<RecipientToken, Long> {
    Optional<RecipientToken> findByTokenHashAndPurpose(String tokenHash, RecipientToken.Purpose purpose);

    @Modifying
    @Query("delete from RecipientToken t where t.recipientId in (select r.id from CampaignRecipient r where r.campaignId = :campaignId)")
    int deleteByCampaignId(@Param("campaignId") Long campaignId);
}
