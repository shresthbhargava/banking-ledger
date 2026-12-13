package com.ledger.banking.repository;

import com.ledger.banking.domain.model.AccountEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AccountEventRepository extends JpaRepository<AccountEvent, Long> {

    @Query("SELECT e FROM AccountEvent e WHERE e.accountId = :accountId ORDER BY e.sequenceNumber ASC")
    List<AccountEvent> findByAccountIdOrderBySequenceNumber(@Param("accountId") UUID accountId);

    @Query("SELECT e FROM AccountEvent e WHERE e.accountId = :accountId " +
            "AND e.sequenceNumber > :afterSequence ORDER BY e.sequenceNumber ASC")
    List<AccountEvent> findByAccountIdAfterSequence(@Param("accountId") UUID accountId,
                                                    @Param("afterSequence") Long afterSequence);

    @Query("SELECT e FROM AccountEvent e WHERE e.transactionId = :transactionId")
    List<AccountEvent> findByTransactionId(@Param("transactionId") UUID transactionId);

    Optional<AccountEvent> findByIdempotencyKey(String idempotencyKey);

    @Query("SELECT COALESCE(MAX(e.sequenceNumber), 0) FROM AccountEvent e WHERE e.accountId = :accountId")
    Long findMaxSequenceNumberByAccountId(@Param("accountId") UUID accountId);

    long countByAccountId(UUID accountId);

    /**
     * The newest event for an account. Its balanceAfter IS the current balance,
     * so the write path reads one indexed row instead of replaying history.
     * Only trustworthy while the caller holds the account's row lock.
     */
    Optional<AccountEvent> findTopByAccountIdOrderBySequenceNumberDesc(UUID accountId);
}