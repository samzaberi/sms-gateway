package com.example.smsgateway.domain;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * State transitions are done with conditional bulk updates so that concurrent workers / DLR
 * threads never overwrite each other through stale entities.
 */
public interface SmsMessageRepository extends JpaRepository<SmsMessage, Long> {

    Optional<SmsMessage> findByRequestId(String requestId);

    /** Locks a batch of due PENDING rows; rows locked by other instances are skipped. */
    @Query(value = """
            select id from sms_message
            where status = 'PENDING' and next_attempt_at <= now()
            order by id
            limit :limit
            for update skip locked
            """, nativeQuery = true)
    List<Long> lockDuePendingIds(@Param("limit") int limit);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update SmsMessage m set m.status = com.example.smsgateway.domain.MessageStatus.SUBMITTING,
                m.attempts = m.attempts + 1, m.updatedAt = :now
            where m.id in :ids
            """)
    int markSubmitting(@Param("ids") Collection<Long> ids, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update SmsMessage m set m.status = com.example.smsgateway.domain.MessageStatus.SUBMITTED,
                m.messageId = :messageId, m.submittedAt = :now, m.errorCode = null, m.updatedAt = :now
            where m.id = :id and m.status = com.example.smsgateway.domain.MessageStatus.SUBMITTING
            """)
    int markSubmitted(@Param("id") long id, @Param("messageId") String messageId, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update SmsMessage m set m.status = com.example.smsgateway.domain.MessageStatus.PENDING,
                m.nextAttemptAt = :nextAttemptAt, m.errorCode = :errorCode, m.updatedAt = :now
            where m.id = :id and m.status = com.example.smsgateway.domain.MessageStatus.SUBMITTING
            """)
    int markForRetry(@Param("id") long id, @Param("nextAttemptAt") Instant nextAttemptAt,
                     @Param("errorCode") String errorCode, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update SmsMessage m set m.status = com.example.smsgateway.domain.MessageStatus.FAILED,
                m.errorCode = :errorCode, m.updatedAt = :now
            where m.id = :id and m.status = com.example.smsgateway.domain.MessageStatus.SUBMITTING
            """)
    int markFailed(@Param("id") long id, @Param("errorCode") String errorCode, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update SmsMessage m set m.status = :status, m.errorCode = :errorCode,
                m.dlrReceivedAt = :now, m.updatedAt = :now
            where m.messageId = :messageId
            """)
    int applyDeliveryReceipt(@Param("messageId") String messageId, @Param("status") MessageStatus status,
                             @Param("errorCode") String errorCode, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update SmsMessage m set m.status = com.example.smsgateway.domain.MessageStatus.SUBMIT_UNKNOWN,
                m.updatedAt = :now
            where m.status = com.example.smsgateway.domain.MessageStatus.SUBMITTING and m.updatedAt < :cutoff
            """)
    int markStuckSubmittingAsUnknown(@Param("cutoff") Instant cutoff, @Param("now") Instant now);
}
