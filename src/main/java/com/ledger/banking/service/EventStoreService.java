package com.ledger.banking.service;

import com.ledger.banking.domain.model.*;
import com.ledger.banking.repository.AccountEventRepository;
import com.ledger.banking.repository.AccountSnapshotRepository;
import com.ledger.banking.repository.OutboxMessageRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class EventStoreService {

    static final long SNAPSHOT_INTERVAL = 100;
    static final String LEDGER_EVENTS_TOPIC = "ledger-events";

    private final AccountEventRepository eventRepository;
    private final AccountSnapshotRepository snapshotRepository;
    private final OutboxMessageRepository outboxRepository;
    private final TransactionProjector projector;
    private final ObjectMapper objectMapper;

    // ---------- write path (caller must hold the account's row lock) ----------

    /**
     * Current balance for the write path: the balanceAfter of the newest event.
     *
     * O(1) with the (account_id, sequence_number) index, instead of replaying
     * every event while holding a row lock. Correct only while the caller holds
     * the account's row lock, because no other transaction can append in between.
     * Full replay is still used on the read path, where it checks the invariant.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public BigDecimal currentBalanceForUpdate(UUID accountId) {
        return eventRepository.findTopByAccountIdOrderBySequenceNumberDesc(accountId)
                .map(AccountEvent::getBalanceAfter)
                .orElse(BigDecimal.ZERO);
    }

    /**
     * Appends one immutable event, and in the SAME transaction:
     *   1. updates the transaction_view read model, so it can never drift from the events;
     *   2. writes an outbox row, so the event reaches Kafka even if Kafka is down right now;
     *   3. records a snapshot every SNAPSHOT_INTERVAL events.
     *
     * Idempotency is decided by LedgerService before it calls this method; the
     * UNIQUE(idempotency_key) constraint is the last line of defence.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public AccountEvent appendEvent(
            UUID accountId,
            EventType eventType,
            UUID transactionId,
            BigDecimal amount,
            EntryType entryType,
            BigDecimal balanceAfter,
            String idempotencyKey,
            Map<String, Object> eventData
    ) {
        long nextSequence = eventRepository.findTopByAccountIdOrderBySequenceNumberDesc(accountId)
                .map(e -> e.getSequenceNumber() + 1)
                .orElse(1L);

        AccountEvent saved = eventRepository.save(AccountEvent.create(
                accountId, eventType, transactionId, amount, entryType,
                balanceAfter, idempotencyKey, nextSequence, eventData
        ));

        projector.projectEvent(saved);

        outboxRepository.save(OutboxMessage.create(
                saved.getEventId(),
                LEDGER_EVENTS_TOPIC,
                accountId.toString(),   // same key -> same partition -> per-account order kept
                toJson(saved)
        ));

        if (nextSequence % SNAPSHOT_INTERVAL == 0) {
            snapshotRepository.insertIfAbsent(accountId, balanceAfter, nextSequence);
        }

        return saved;
    }

    @Transactional(readOnly = true)
    public Optional<AccountEvent> findByIdempotencyKey(String idempotencyKey) {
        return eventRepository.findByIdempotencyKey(idempotencyKey);
    }

    @Transactional(readOnly = true)
    public List<AccountEvent> findByTransactionId(UUID transactionId) {
        return eventRepository.findByTransactionId(transactionId);
    }

    // ---------- read / audit path ----------

    /**
     * Balance from the latest snapshot plus the events after it, checked
     * against the stored balanceAfter of the last event.
     */
    @Transactional(readOnly = true)
    public BigDecimal replayBalanceWithSnapshot(UUID accountId) {
        AccountSnapshot snapshot = snapshotRepository.findLatestByAccountId(accountId).orElse(null);

        BigDecimal balance = snapshot != null ? snapshot.getBalance() : BigDecimal.ZERO;
        long startSequence = snapshot != null ? snapshot.getSequenceNumber() : 0;

        List<AccountEvent> events = eventRepository.findByAccountIdAfterSequence(accountId, startSequence);
        for (AccountEvent event : events) {
            balance = applyEvent(balance, event);
        }

        if (!events.isEmpty()) {
            BigDecimal lastStored = events.get(events.size() - 1).getBalanceAfter();
            if (balance.compareTo(lastStored) != 0) {
                log.error("LEDGER INVARIANT VIOLATION (snapshot)! accountId={}, replayed={}, stored={}",
                        accountId, balance, lastStored);
                throw new IllegalStateException("Ledger invariant violated after snapshot replay");
            }
        }
        return balance;
    }

    /**
     * Replays EVERY event for an account and checks the result against the
     * stored balance. The audit path: proves the stored balances are right.
     */
    @Transactional(readOnly = true)
    public BigDecimal replayBalance(UUID accountId) {
        List<AccountEvent> events = eventRepository.findByAccountIdOrderBySequenceNumber(accountId);
        if (events.isEmpty()) {
            return BigDecimal.ZERO;
        }

        BigDecimal balance = BigDecimal.ZERO;
        for (AccountEvent event : events) {
            balance = applyEvent(balance, event);
        }

        BigDecimal lastStoredBalance = events.get(events.size() - 1).getBalanceAfter();
        if (balance.compareTo(lastStoredBalance) != 0) {
            log.error("LEDGER INVARIANT VIOLATION! accountId={}, replayed={}, stored={}",
                    accountId, balance, lastStoredBalance);
            throw new IllegalStateException(
                    "Ledger invariant violated: replayed balance does not match stored balance");
        }
        return balance;
    }

    @Transactional(readOnly = true)
    public List<AccountEvent> getEventHistory(UUID accountId) {
        return eventRepository.findByAccountIdOrderBySequenceNumber(accountId);
    }

    // ---------- private helpers ----------

    private BigDecimal applyEvent(BigDecimal currentBalance, AccountEvent event) {
        if (event.getEventType() == EventType.ACCOUNT_CREATED
                || event.getEventType() == EventType.SNAPSHOT_RECORDED) {
            return currentBalance;
        }
        return switch (event.getEntryType()) {
            case CREDIT -> currentBalance.add(event.getAmount());
            case DEBIT  -> currentBalance.subtract(event.getAmount());
        };
    }

    /** A stable message format for consumers; amounts as strings to keep exact decimals. */
    private String toJson(AccountEvent e) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("eventId", e.getEventId());
        message.put("accountId", e.getAccountId().toString());
        message.put("transactionId", e.getTransactionId().toString());
        message.put("eventType", e.getEventType().name());
        message.put("entryType", e.getEntryType().name());
        message.put("amount", e.getAmount().toPlainString());
        message.put("balanceAfter", e.getBalanceAfter().toPlainString());
        message.put("sequenceNumber", e.getSequenceNumber());
        message.put("createdAt", e.getCreatedAt().toString());
        message.put("data", e.getEventData());
        return objectMapper.writeValueAsString(message);
    }
}
