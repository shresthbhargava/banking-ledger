package com.ledger.banking.repository;

import com.ledger.banking.domain.model.Account;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface AccountRepository extends JpaRepository<Account, UUID> {

    /**
     * Loads an account with a PESSIMISTIC_WRITE lock (SELECT ... FOR UPDATE).
     *
     * This is critical for transactional integrity. When a transfer or deposit
     * starts, we lock the account row so other transactions modifying the same
     * account must wait. Without this, two concurrent deposits could both read
     * the same balance and produce conflicting events.
     *
     * The lock is automatically released when the surrounding transaction
     * commits or rolls back.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Account a WHERE a.accountId = :accountId")
    Optional<Account> findByIdForUpdate(@Param("accountId") UUID accountId);
}