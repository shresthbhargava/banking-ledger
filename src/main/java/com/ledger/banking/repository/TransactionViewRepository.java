package com.ledger.banking.repository;

import com.ledger.banking.domain.model.TransactionView;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;


public interface TransactionViewRepository extends JpaRepository<TransactionView, Long> {

    /** Get paginated transaction history for one account, newest first */
    Page<TransactionView> findByAccountIdOrderByCreatedAtDesc(UUID accountId, Pageable pageable);

    /** Check if an event was already projected (prevents duplicates) */
    boolean existsByEventId(Long eventId);
}