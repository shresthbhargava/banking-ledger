package com.ledger.banking.repository;

import com.ledger.banking.domain.model.AccountSnapshot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

public interface AccountSnapshotRepository extends JpaRepository<AccountSnapshot, Long> {

    @Query("SELECT s FROM AccountSnapshot s WHERE s.accountId = :accountId " +
            "ORDER BY s.sequenceNumber DESC LIMIT 1")
    Optional<AccountSnapshot> findLatestByAccountId(@Param("accountId") UUID accountId);

    /**
     * Writes a snapshot, or does nothing if one already exists at that
     * sequence number. A failed snapshot must never fail the money movement
     * that triggered it, and a caught exception would not achieve that: the
     * surrounding transaction would already be marked rollback-only.
     */
    @Modifying
    @Query(value = "INSERT INTO account_snapshots (account_id, balance, sequence_number, created_at) " +
                   "VALUES (:accountId, :balance, :sequenceNumber, NOW()) " +
                   "ON CONFLICT (account_id, sequence_number) DO NOTHING",
           nativeQuery = true)
    int insertIfAbsent(@Param("accountId") UUID accountId,
                       @Param("balance") BigDecimal balance,
                       @Param("sequenceNumber") long sequenceNumber);
}
