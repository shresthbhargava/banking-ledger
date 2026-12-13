package com.ledger.banking.controller;

import com.ledger.banking.domain.model.AccountEvent;
import com.ledger.banking.domain.model.TransactionView;
import com.ledger.banking.service.LedgerService;
import com.ledger.banking.service.TransactionQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/accounts/{accountId}")
@RequiredArgsConstructor
public class LedgerController {

    private final LedgerService ledgerService;
    private final TransactionQueryService queryService;

    @GetMapping("/transactions/paged")
    public ResponseEntity<Page<TransactionView>> getPagedTransactions(
            @PathVariable UUID accountId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        Pageable pageable = org.springframework.data.domain.PageRequest.of(page, size);
        return ResponseEntity.ok(queryService.getTransactionHistory(accountId, pageable));
    }
    @PostMapping("/deposit")
    public ResponseEntity<TransactionResponse> deposit(
            @PathVariable UUID accountId,
            @RequestBody DepositRequest request
    ) {
        LedgerService.MovementResult result = ledgerService.deposit(
                accountId, request.amount(), request.idempotencyKey()
        );
        return ResponseEntity.ok(TransactionResponse.from("DEPOSITED", result));
    }

    @PostMapping("/withdraw")
    public ResponseEntity<TransactionResponse> withdraw(
            @PathVariable UUID accountId,
            @RequestBody WithdrawRequest request
    ) {
        LedgerService.MovementResult result = ledgerService.withdraw(
                accountId, request.amount(), request.idempotencyKey()
        );
        return ResponseEntity.ok(TransactionResponse.from("WITHDRAWN", result));
    }

    @GetMapping("/balance")
    public ResponseEntity<BalanceResponse> getBalance(@PathVariable UUID accountId) {
        BigDecimal balance = ledgerService.getBalance(accountId);
        return ResponseEntity.ok(new BalanceResponse(accountId, balance, Instant.now()));
    }

    @GetMapping("/transactions")
    public ResponseEntity<List<TransactionHistoryItem>> getTransactionHistory(
            @PathVariable UUID accountId
    ) {
        List<AccountEvent> events = ledgerService.getTransactionHistory(accountId);
        return ResponseEntity.ok(
                events.stream().map(TransactionHistoryItem::from).toList()
        );
    }

    // POST, not PUT: each call creates a new transfer. PUT promises the same
    // effect however often it is sent, which here comes from the idempotency key.
    @PostMapping("/transfers")
    public ResponseEntity<TransferResponse> transfer(
            @PathVariable UUID accountId,  // source account (from URL)
            @RequestBody TransferRequest request
    ) {
        LedgerService.TransferResult result = ledgerService.transfer(
                accountId, request.toAccountId(), request.amount(), request.idempotencyKey()
        );
        return ResponseEntity.ok(new TransferResponse(
                result.transactionId(),
                result.fromAccountId(),
                result.toAccountId(),
                result.amount(),
                result.fromAccountBalance(),
                result.toAccountBalance(),
                result.replayed(),
                Instant.now()
        ));
    }

    // ---------- DTOs ----------
    public record TransferRequest(UUID toAccountId, BigDecimal amount, String idempotencyKey) {}

    public record TransferResponse(
            UUID transactionId,
            UUID fromAccountId,
            UUID toAccountId,
            BigDecimal amount,
            BigDecimal fromAccountBalance,
            BigDecimal toAccountBalance,
            boolean replayed,
            Instant timestamp
    ) {}

    // ---------- DTOs ----------

    public record DepositRequest(BigDecimal amount, String idempotencyKey) {}
    public record WithdrawRequest(BigDecimal amount, String idempotencyKey) {}

    /** replayed = true when this is the stored result of an earlier request with the same key. */
    public record TransactionResponse(
            String status, UUID transactionId, BigDecimal amount, BigDecimal newBalance,
            boolean replayed, Instant timestamp
    ) {
        static TransactionResponse from(String status, LedgerService.MovementResult r) {
            return new TransactionResponse(status, r.transactionId(), r.amount(), r.newBalance(),
                    r.replayed(), Instant.now());
        }
    }

    public record BalanceResponse(UUID accountId, BigDecimal balance, Instant asOf) {}

    public record TransactionHistoryItem(
            Long eventId,
            String eventType,
            String entryType,
            BigDecimal amount,
            BigDecimal balanceAfter,
            Long sequenceNumber,
            Instant createdAt
    ) {
        public static TransactionHistoryItem from(AccountEvent e) {
            return new TransactionHistoryItem(
                    e.getEventId(),
                    e.getEventType().name(),
                    e.getEntryType().name(),
                    e.getAmount(),
                    e.getBalanceAfter(),
                    e.getSequenceNumber(),
                    e.getCreatedAt()
            );
        }
    }
}