package com.example.questionnaire.repository;

import com.example.questionnaire.model.MailDelivery;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface MailDeliveryRepository extends JpaRepository<MailDelivery, Long> {
    @Query("select d from MailDelivery d where d.status = com.example.questionnaire.model.MailDelivery$Status.QUEUED "
            + "and d.nextAttemptAt <= :now order by d.nextAttemptAt, d.id")
    List<MailDelivery> findDue(@Param("now") LocalDateTime now, Pageable page);

    List<MailDelivery> findByCampaignIdOrderByIdDesc(Long campaignId, Pageable page);

    long countByCampaignIdAndStatus(Long campaignId, MailDelivery.Status status);

    boolean existsByRecipientIdAndKindAndStatusIn(Long recipientId, MailDelivery.Kind kind,
                                                  java.util.Collection<MailDelivery.Status> statuses);

    @Modifying
    @Query("delete from MailDelivery d where d.campaignId = :campaignId")
    int deleteByCampaignId(@Param("campaignId") Long campaignId);

    java.util.Optional<MailDelivery> findFirstByRecipientIdOrderByIdDesc(Long recipientId);

    List<MailDelivery> findByStatusAndNextAttemptAtBefore(MailDelivery.Status status, LocalDateTime before);
}
