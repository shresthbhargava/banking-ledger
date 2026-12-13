package com.ledger.banking.service;

import com.ledger.banking.domain.model.TransactionView;
import com.ledger.banking.repository.TransactionViewRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

/**
 * Read-side service. All queries here hit transaction_view, NOT account_events.
 * This is the CQRS "query" side — fast, clean, easy to search.
 */
@Service
@RequiredArgsConstructor
public class TransactionQueryService {

    private final TransactionViewRepository viewRepository;

    /**
     * Get paginated transaction history for an account.
     * Like GPay's "View All Transactions" page.
     *
     * Page 0, size 10 = first 10 transactions (newest first)
     * Page 1, size 10 = next 10 transactions
     */
    @Transactional(readOnly = true)
    public Page<TransactionView> getTransactionHistory(UUID accountId, Pageable pageable) {
        return viewRepository.findByAccountIdOrderByCreatedAtDesc(accountId, pageable);
    }
}
