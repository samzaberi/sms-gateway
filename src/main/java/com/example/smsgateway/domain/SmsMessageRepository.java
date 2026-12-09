package com.example.smsgateway.domain;

import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Rows are inserted once a submit succeeds; after that only delivery receipts change them, through
 * a conditional bulk update so DLR threads never overwrite each other through stale entities.
 */
public interface SmsMessageRepository extends JpaRepository<SmsMessage, Long> {

    Optional<SmsMessage> findByRequestId(String requestId);

    boolean existsByRequestId(String requestId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update SmsMessage m set m.status = :status, m.errorCode = :errorCode,
                m.dlrReceivedAt = :now, m.updatedAt = :now
            where m.messageId = :messageId
            """)
    int applyDeliveryReceipt(@Param("messageId") String messageId, @Param("status") MessageStatus status,
                             @Param("errorCode") String errorCode, @Param("now") Instant now);
}
