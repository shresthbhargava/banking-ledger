package com.ledger.banking.repository;

import com.ledger.banking.domain.model.OutboxMessage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface OutboxMessageRepository extends JpaRepository<OutboxMessage, Long> {

    /**
     * Claims the oldest unpublished messages.
     *
     * FOR UPDATE SKIP LOCKED lets several app instances poll at once: each
     * locks a different batch instead of waiting for (or double-sending) the
     * rows another instance is already publishing.
     */
    @Query(value = "SELECT * FROM ledger_outbox WHERE published_at IS NULL " +
                   "ORDER BY id LIMIT :limit FOR UPDATE SKIP LOCKED",
           nativeQuery = true)
    List<OutboxMessage> lockNextUnpublished(@Param("limit") int limit);

    long countByPublishedAtIsNull();
}
