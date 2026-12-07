package com.example.questionnaire.events;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface EventOutboxRepository extends JpaRepository<EventOutbox, Long> {

    boolean existsByEventId(String eventId);

    @Query("select coalesce(max(o.revision), 0) from EventOutbox o where o.submissionId = :submissionId")
    int maxRevision(@Param("submissionId") String submissionId);

    @Query("select o from EventOutbox o where o.status = :status and (o.nextAttemptAt is null or o.nextAttemptAt <= :now) order by o.seq")
    List<EventOutbox> findDue(@Param("status") EventOutbox.Status status, @Param("now") LocalDateTime now, Pageable page);

    /** The sink's feed: everything after the checkpoint that is older than the cutoff (so a slow transaction's
     *  lower seq is not skipped), in order, whatever its publish status. */
    List<EventOutbox> findBySeqGreaterThanAndCreatedAtBeforeOrderBySeq(long seq, LocalDateTime createdBefore, Pageable page);

    long countByStatus(EventOutbox.Status status);

    @Query("select min(o.createdAt) from EventOutbox o where o.status = :status")
    LocalDateTime oldest(@Param("status") EventOutbox.Status status);

    @Query("select r.submissionId from UserResponse r where r.submissionId is not null "
            + "and not exists (select 1 from EventOutbox o where o.submissionId = r.submissionId) "
            + "and r.submissionId > :after group by r.submissionId order by r.submissionId")
    List<String> submissionsWithoutEvent(@Param("after") String after, Pageable page);

    @org.springframework.transaction.annotation.Transactional
    @Modifying
    @Query("update EventOutbox o set o.status = com.example.questionnaire.events.EventOutbox.Status.PENDING, o.attempts = 0, "
            + "o.nextAttemptAt = null, o.lastError = null where o.status = com.example.questionnaire.events.EventOutbox.Status.FAILED")
    int requeueFailed();

    @org.springframework.transaction.annotation.Transactional
    @Modifying
    @Query("delete from EventOutbox o where ((o.status = com.example.questionnaire.events.EventOutbox.Status.SENT and o.sentAt < :before) "
            + "or (o.status = com.example.questionnaire.events.EventOutbox.Status.UNPUBLISHED and o.createdAt < :before)) "
            + "and (:maxSeq is null or o.seq <= :maxSeq)")
    int purgeDone(@Param("before") LocalDateTime before, @Param("maxSeq") Long maxSeq);
}
