package com.ledger.banking.service;

import com.ledger.banking.domain.model.Account;
import com.ledger.banking.domain.model.AccountEvent;
import com.ledger.banking.domain.model.TransactionView;
import com.ledger.banking.repository.AccountRepository;
import com.ledger.banking.repository.TransactionViewRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

/**
 * Maintains the transaction_view read model (CQRS).
 *
 * Runs INSIDE the transaction that appends the event (Propagation.MANDATORY),
 * so the read model commits or rolls back together with the event. Before,
 * it ran after commit in a separate transaction, and a failure there was only
 * logged: the read model silently lost that event for good.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TransactionProjector {

    private final TransactionViewRepository viewRepository;
    private final AccountRepository accountRepository;

    @Transactional(propagation = Propagation.MANDATORY)
    public void projectEvent(AccountEvent event) {
        if (viewRepository.existsByEventId(event.getEventId())) {
            return;
        }

        String ownerName = accountRepository.findById(event.getAccountId())
                .map(Account::getOwnerName)
                .orElse("UNKNOWN");

        UUID counterparty = extractCounterparty(event.getEventData());
        String description = extractDescription(event.getEventData());

        viewRepository.save(TransactionView.from(event, ownerName, counterparty, description));
        log.debug("Projected event {} to transaction_view", event.getEventId());
    }

    private UUID extractCounterparty(Map<String, Object> data) {
        Object val = data.get("counterpartyAccountId");
        if (val == null) return null;
        try { return UUID.fromString(val.toString()); }
        catch (IllegalArgumentException e) { return null; }
    }

    private String extractDescription(Map<String, Object> data) {
        Object val = data.get("description");
        return val != null ? val.toString() : null;
    }
}
