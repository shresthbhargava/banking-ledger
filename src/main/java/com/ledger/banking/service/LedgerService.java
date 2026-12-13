package com.ledger.banking.service;

import com.ledger.banking.domain.exception.AccountNotFoundException;
import com.ledger.banking.domain.exception.CurrencyMismatchException;
import com.ledger.banking.domain.exception.DuplicateTransactionException;
import com.ledger.banking.domain.exception.InsufficientFundsException;
import com.ledger.banking.domain.model.*;
import com.ledger.banking.repository.AccountRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Deposits, withdrawals and transfers.
 *
 * Every operation follows the same steps inside ONE database transaction:
 *   1. validate the input (no database access);
 *   2. lock every account it touches, in sorted UUID order (no deadlocks);
 *   3. check the idempotency key: a retry returns the ORIGINAL result;
 *   4. check business rules (currency, funds) against the locked state;
 *   5. append a balanced pair of events (one DEBIT, one CREDIT).
 *
 * The key check happens AFTER locking on purpose: two concurrent requests with
 * the same key on the same account queue on the row lock, so the second one
 * sees the first one's committed event and replays it instead of applying twice.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LedgerService {

    /** Client keys: 1-200 chars of letters, digits, '.', '_' or '-'. */
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._-]{1,200}");
    /** Suffixes for the second leg's internal key; ':' can't appear in client keys, so no clash. */
    private static final String CREDIT_LEG_SUFFIX = ":credit";
    private static final String EXTERNAL_LEG_SUFFIX = ":external";
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("1000000000000"); // 1 trillion per operation

    private final AccountRepository accountRepository;
    private final EventStoreService eventStoreService;

    // =========================================================================
    // TRANSFER
    // =========================================================================

    /**
     * Moves money between two customer accounts in the same currency.
     * Produces TRANSFER_DEBITED on the source and TRANSFER_CREDITED on the
     * destination, sharing one transactionId.
     */
    @Transactional
    public TransferResult transfer(UUID fromAccountId, UUID toAccountId,
                                   BigDecimal amount, String idempotencyKey) {
        requirePresent(fromAccountId, "fromAccountId");
        requirePresent(toAccountId, "toAccountId");
        if (fromAccountId.equals(toAccountId)) {
            throw new IllegalArgumentException("Cannot transfer to the same account");
        }
        validateAmount(amount);
        validateIdempotencyKey(idempotencyKey);

        Map<UUID, Account> locked = lockInOrder(fromAccountId, toAccountId);
        Account from = locked.get(fromAccountId);
        Account to = locked.get(toAccountId);
        rejectExternal(from, "Transfer");
        rejectExternal(to, "Transfer");

        Optional<AccountEvent> previous = eventStoreService.findByIdempotencyKey(idempotencyKey);
        if (previous.isPresent()) {
            return replayTransfer(previous.get(), fromAccountId, toAccountId, amount, idempotencyKey);
        }

        if (from.getCurrency() != to.getCurrency()) {
            throw new CurrencyMismatchException("Cannot transfer " + from.getCurrency()
                    + " to an account in " + to.getCurrency());
        }

        BigDecimal newFromBalance = eventStoreService.currentBalanceForUpdate(fromAccountId).subtract(amount);
        BigDecimal newToBalance = eventStoreService.currentBalanceForUpdate(toAccountId).add(amount);

        if (!from.getOverdraftEnabled() && newFromBalance.signum() < 0) {
            throw new InsufficientFundsException("Insufficient funds for transfer. Source balance: "
                    + newFromBalance.add(amount) + ", attempted transfer: " + amount);
        }

        UUID transactionId = UUID.randomUUID();
        eventStoreService.appendEvent(fromAccountId, EventType.TRANSFER_DEBITED, transactionId,
                amount, EntryType.DEBIT, newFromBalance, idempotencyKey,
                Map.of("counterpartyAccountId", toAccountId.toString(),
                        "direction", "OUTGOING",
                        "description", "Transfer to " + toAccountId));
        eventStoreService.appendEvent(toAccountId, EventType.TRANSFER_CREDITED, transactionId,
                amount, EntryType.CREDIT, newToBalance, idempotencyKey + CREDIT_LEG_SUFFIX,
                Map.of("counterpartyAccountId", fromAccountId.toString(),
                        "direction", "INCOMING",
                        "description", "Transfer from " + fromAccountId));

        log.info("Transfer completed: txn={}, from={}, to={}, amount={}",
                transactionId, fromAccountId, toAccountId, amount);
        return new TransferResult(transactionId, fromAccountId, toAccountId, amount,
                newFromBalance, newToBalance, false);
    }

    /**
     * Result of a transfer. replayed = true means the idempotency key had
     * already been used for this exact transfer, and this is the original result.
     */
    public record TransferResult(
            UUID transactionId,
            UUID fromAccountId,
            UUID toAccountId,
            BigDecimal amount,
            BigDecimal fromAccountBalance,
            BigDecimal toAccountBalance,
            boolean replayed
    ) {}

    // =========================================================================
    // DEPOSIT / WITHDRAW
    // =========================================================================

    /**
     * Credits a customer account and debits the EXTERNAL account of the same
     * currency. Returns the balance right after this deposit; a retry with the
     * same key returns that same original balance.
     */
    @Transactional
    public MovementResult deposit(UUID accountId, BigDecimal amount, String idempotencyKey) {
        return moveExternalMoney(accountId, amount, idempotencyKey, EventType.MONEY_DEPOSITED);
    }

    /**
     * Debits a customer account and credits the EXTERNAL account of the same
     * currency. Rejected if it would overdraw an account without overdraft.
     */
    @Transactional
    public MovementResult withdraw(UUID accountId, BigDecimal amount, String idempotencyKey) {
        return moveExternalMoney(accountId, amount, idempotencyKey, EventType.MONEY_WITHDRAWN);
    }

    /** Result of a deposit or withdrawal; replayed as in {@link TransferResult}. */
    public record MovementResult(UUID transactionId, BigDecimal amount, BigDecimal newBalance, boolean replayed) {}

    private MovementResult moveExternalMoney(UUID accountId, BigDecimal amount,
                                             String idempotencyKey, EventType type) {
        requirePresent(accountId, "accountId");
        validateAmount(amount);
        validateIdempotencyKey(idempotencyKey);
        String operation = type == EventType.MONEY_DEPOSITED ? "Deposit" : "Withdrawal";

        // The customer row must be read first to learn its currency, and so
        // which EXTERNAL account to lock. A plain read takes no lock; both
        // rows are then locked together in sorted order.
        Account unlocked = accountRepository.findById(accountId)
                .orElseThrow(() -> new AccountNotFoundException("Account not found: " + accountId));
        rejectExternal(unlocked, operation);
        UUID externalId = ExternalAccount.idFor(unlocked.getCurrency());

        Map<UUID, Account> locked = lockInOrder(accountId, externalId);
        Account account = locked.get(accountId);

        Optional<AccountEvent> previous = eventStoreService.findByIdempotencyKey(idempotencyKey);
        if (previous.isPresent()) {
            AccountEvent original = previous.get();
            requireSameRequest(original, type, accountId, amount, null, idempotencyKey);
            return new MovementResult(original.getTransactionId(), original.getAmount(),
                    original.getBalanceAfter(), true);
        }

        boolean deposit = type == EventType.MONEY_DEPOSITED;
        BigDecimal newBalance = deposit
                ? eventStoreService.currentBalanceForUpdate(accountId).add(amount)
                : eventStoreService.currentBalanceForUpdate(accountId).subtract(amount);

        if (!deposit && !account.getOverdraftEnabled() && newBalance.signum() < 0) {
            throw new InsufficientFundsException("Insufficient funds. Current balance: "
                    + newBalance.add(amount) + ", attempted withdrawal: " + amount);
        }

        BigDecimal externalBalance = eventStoreService.currentBalanceForUpdate(externalId);
        BigDecimal newExternalBalance = deposit ? externalBalance.subtract(amount) : externalBalance.add(amount);

        UUID transactionId = UUID.randomUUID();
        eventStoreService.appendEvent(accountId, type, transactionId, amount,
                deposit ? EntryType.CREDIT : EntryType.DEBIT, newBalance, idempotencyKey,
                Map.of("description", operation,
                        "counterpartyAccountId", externalId.toString()));
        eventStoreService.appendEvent(externalId, type, transactionId, amount,
                deposit ? EntryType.DEBIT : EntryType.CREDIT, newExternalBalance,
                idempotencyKey + EXTERNAL_LEG_SUFFIX,
                Map.of("description", "External " + operation.toLowerCase() + " counterpart",
                        "counterpartyAccountId", accountId.toString()));

        log.info("{} completed: accountId={}, amount={}, newBalance={}", operation, accountId, amount, newBalance);
        return new MovementResult(transactionId, amount, newBalance, false);
    }

    // =========================================================================
    // QUERIES
    // =========================================================================

    /** Current balance, recomputed from snapshot + events and checked against stored balances. */
    @Transactional(readOnly = true)
    public BigDecimal getBalance(UUID accountId) {
        Account account = loadAccountOrThrow(accountId);
        if (account.getAccountType() == AccountType.EXTERNAL) {
            throw new IllegalArgumentException("Cannot query EXTERNAL account balance");
        }
        return eventStoreService.replayBalanceWithSnapshot(accountId);
    }

    @Transactional(readOnly = true)
    public List<AccountEvent> getTransactionHistory(UUID accountId) {
        Account account = loadAccountOrThrow(accountId);
        if (account.getAccountType() == AccountType.EXTERNAL) {
            throw new IllegalArgumentException("Cannot query EXTERNAL account history");
        }
        return eventStoreService.getEventHistory(accountId);
    }

    // =========================================================================
    // helpers
    // =========================================================================

    /**
     * Locks accounts with SELECT ... FOR UPDATE in sorted UUID order.
     *
     * Without a fixed order, a transfer A->B (locks A, waits for B) and B->A
     * (locks B, waits for A) deadlock. Every write path locks through here, so
     * all transactions take locks in the same global order.
     */
    private Map<UUID, Account> lockInOrder(UUID... accountIds) {
        Map<UUID, Account> locked = new HashMap<>();
        Arrays.stream(accountIds).distinct().sorted().forEach(id ->
                locked.put(id, accountRepository.findByIdForUpdate(id)
                        .orElseThrow(() -> new AccountNotFoundException("Account not found: " + id))));
        return locked;
    }

    private TransferResult replayTransfer(AccountEvent original, UUID fromAccountId, UUID toAccountId,
                                          BigDecimal amount, String idempotencyKey) {
        requireSameRequest(original, EventType.TRANSFER_DEBITED, fromAccountId, amount, toAccountId, idempotencyKey);
        AccountEvent creditLeg = eventStoreService.findByTransactionId(original.getTransactionId()).stream()
                .filter(e -> e.getEntryType() == EntryType.CREDIT)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "Transfer " + original.getTransactionId() + " has no credit leg"));
        return new TransferResult(original.getTransactionId(), fromAccountId, toAccountId,
                original.getAmount(), original.getBalanceAfter(), creditLeg.getBalanceAfter(), true);
    }

    /**
     * A reused key is only a retry if everything matches. The same key with a
     * different account, amount or operation is almost always a client bug,
     * so it is rejected instead of silently returning an unrelated result.
     */
    private void requireSameRequest(AccountEvent original, EventType type, UUID accountId,
                                    BigDecimal amount, UUID counterpartyId, String idempotencyKey) {
        boolean same = original.getEventType() == type
                && original.getAccountId().equals(accountId)
                && original.getAmount().compareTo(amount) == 0
                && (counterpartyId == null
                    || counterpartyId.toString().equals(original.getEventData().get("counterpartyAccountId")));
        if (!same) {
            throw new DuplicateTransactionException(
                    "Idempotency key already used for a different request: " + idempotencyKey);
        }
    }

    private void rejectExternal(Account account, String operation) {
        if (account.getAccountType() == AccountType.EXTERNAL) {
            throw new IllegalArgumentException(
                    operation + " cannot be performed directly on an EXTERNAL account");
        }
    }

    private void requirePresent(UUID id, String name) {
        if (id == null) {
            throw new IllegalArgumentException(name + " is required");
        }
    }

    private void validateAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("Amount must be greater than zero");
        }
        if (amount.stripTrailingZeros().scale() > 4) {
            throw new IllegalArgumentException("Amount can have at most 4 decimal places");
        }
        if (amount.compareTo(MAX_AMOUNT) > 0) {
            // NUMERIC(19,4) holds up to 10^15; reject early instead of failing in the database
            throw new IllegalArgumentException("Amount cannot exceed " + MAX_AMOUNT.toPlainString());
        }
    }

    private void validateIdempotencyKey(String key) {
        if (key == null || !IDEMPOTENCY_KEY.matcher(key).matches()) {
            throw new IllegalArgumentException(
                    "idempotencyKey is required: 1-200 letters, digits, '.', '_' or '-'");
        }
    }

    private Account loadAccountOrThrow(UUID accountId) {
        return accountRepository.findById(accountId)
                .orElseThrow(() -> new AccountNotFoundException("Account not found: " + accountId));
    }
}
