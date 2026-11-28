package com.example.smsgateway.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UnmatchedDlrRepository extends JpaRepository<UnmatchedDlr, Long> {

    List<UnmatchedDlr> findByMessageIdOrderByReceivedAtAsc(String messageId);

    List<UnmatchedDlr> findTop500ByOrderByReceivedAtAsc();

    @Modifying
    @Query("delete from UnmatchedDlr d where d.receivedAt < :cutoff")
    int deleteOlderThan(@Param("cutoff") Instant cutoff);
}
