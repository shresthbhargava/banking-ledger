package com.ledger.banking.service;

import com.ledger.banking.TestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import com.ledger.banking.domain.exception.*;
import com.ledger.banking.domain.model.*;
import com.ledger.banking.repository.AccountEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class LedgerServiceIntegrationTest {

    @Autowired private AccountService accountService;
    @Autowired private LedgerService ledgerService;
    @Autowired private AccountEventRepository eventRepository;
    @Autowired private JdbcTemplate jdbc;

    private UUID accountId;

    @BeforeEach
    void setup() {
        TestDatabase.reset(jdbc);

        Account account = accountService.createAccount(
                "Test User", AccountType.CHECKING, Currency.USD, false
        );
        accountId = account.getAccountId();
    }

    @Test
    void shouldStartWithZeroBalance() {
        BigDecimal balance = ledgerService.getBalance(accountId);
        assertThat(balance).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void shouldProcessDepositAndReflectInBalance() {
        ledgerService.deposit(accountId, new BigDecimal("100.00"), "idem-deposit-1");
        ledgerService.deposit(accountId, new BigDecimal("50.00"),  "idem-deposit-2");

        BigDecimal balance = ledgerService.getBalance(accountId);
        assertThat(balance).isEqualByComparingTo(new BigDecimal("150.00"));
    }

    @Test
    void shouldProcessWithdrawalAndReflectInBalance() {
        ledgerService.deposit(accountId, new BigDecimal("100.00"), "idem-deposit-1");
        ledgerService.withdraw(accountId, new BigDecimal("30.00"), "idem-withdraw-1");

        BigDecimal balance = ledgerService.getBalance(accountId);
        assertThat(balance).isEqualByComparingTo(new BigDecimal("70.00"));
    }

    @Test
    void retryWithSameKeyReturnsOriginalResultWithoutApplyingTwice() {
        LedgerService.MovementResult first =
                ledgerService.deposit(accountId, new BigDecimal("100.00"), "idem-retry");
        ledgerService.deposit(accountId, new BigDecimal("50.00"), "idem-later");

        // The client timed out and retries the first request
        LedgerService.MovementResult retry =
                ledgerService.deposit(accountId, new BigDecimal("100.00"), "idem-retry");

        assertThat(first.replayed()).isFalse();
        assertThat(retry.replayed()).isTrue();
        assertThat(retry.transactionId()).isEqualTo(first.transactionId());
        // The ORIGINAL response (balance right after that deposit), not today's balance
        assertThat(retry.newBalance()).isEqualByComparingTo("100.00");
        assertThat(ledgerService.getBalance(accountId)).isEqualByComparingTo("150.00");
    }

    @Test
    void sameKeyWithDifferentRequestIsRejected() {
        ledgerService.deposit(accountId, new BigDecimal("100.00"), "idem-duplicate");

        assertThatThrownBy(() ->
                ledgerService.deposit(accountId, new BigDecimal("200.00"), "idem-duplicate")
        )
                .isInstanceOf(DuplicateTransactionException.class)
                .hasMessageContaining("different request");

        assertThatThrownBy(() ->
                ledgerService.withdraw(accountId, new BigDecimal("100.00"), "idem-duplicate")
        )
                .isInstanceOf(DuplicateTransactionException.class);

        assertThat(ledgerService.getBalance(accountId))
                .isEqualByComparingTo(new BigDecimal("100.00"));
    }

    @Test
    void shouldRejectMissingOrMalformedIdempotencyKey() {
        assertThatThrownBy(() -> ledgerService.deposit(accountId, new BigDecimal("10.00"), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ledgerService.deposit(accountId, new BigDecimal("10.00"), ""))
                .isInstanceOf(IllegalArgumentException.class);
        // ':' is reserved for the internal keys of the second leg
        assertThatThrownBy(() -> ledgerService.deposit(accountId, new BigDecimal("10.00"), "abc:credit"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectAmountsWithMoreThanFourDecimals() {
        assertThatThrownBy(() -> ledgerService.deposit(accountId, new BigDecimal("1.00001"), "idem-scale"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ledgerService.deposit(accountId, new BigDecimal("1000000000000.01"), "idem-huge"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldNotAllowCreatingExternalAccounts() {
        assertThatThrownBy(() -> accountService.createAccount(
                "Sneaky", AccountType.EXTERNAL, Currency.USD, true))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectWithdrawalWhenInsufficientFunds() {
        ledgerService.deposit(accountId, new BigDecimal("50.00"), "idem-deposit-1");

        assertThatThrownBy(() ->
                ledgerService.withdraw(accountId, new BigDecimal("100.00"), "idem-withdraw-1")
        )
                .isInstanceOf(InsufficientFundsException.class);

        // Balance unchanged
        assertThat(ledgerService.getBalance(accountId))
                .isEqualByComparingTo(new BigDecimal("50.00"));
    }

    @Test
    void shouldAllowOverdraftWhenEnabled() {
        // Create a new account with overdraft enabled
        Account overdraftAccount = accountService.createAccount(
                "Overdraft User", AccountType.CHECKING, Currency.USD, true
        );

        ledgerService.withdraw(
                overdraftAccount.getAccountId(),
                new BigDecimal("100.00"),
                "idem-overdraft-1"
        );

        // Balance should be -100
        assertThat(ledgerService.getBalance(overdraftAccount.getAccountId()))
                .isEqualByComparingTo(new BigDecimal("-100.00"));
    }

    @Test
    void shouldRejectNegativeDeposit() {
        assertThatThrownBy(() ->
                ledgerService.deposit(accountId, new BigDecimal("-50.00"), "idem-negative")
        )
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() ->
                ledgerService.deposit(accountId, BigDecimal.ZERO, "idem-zero")
        )
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectDepositToNonExistentAccount() {
        assertThatThrownBy(() ->
                ledgerService.deposit(UUID.randomUUID(), new BigDecimal("100.00"), "idem-nope")
        )
                .isInstanceOf(AccountNotFoundException.class);
    }

    @Test
    void shouldReturnFullTransactionHistory() {
        ledgerService.deposit(accountId, new BigDecimal("100.00"), "idem-1");
        ledgerService.deposit(accountId, new BigDecimal("50.00"),  "idem-2");
        ledgerService.withdraw(accountId, new BigDecimal("30.00"), "idem-3");

        var history = ledgerService.getTransactionHistory(accountId);
        assertThat(history).hasSize(3);
        assertThat(history.get(0).getEventType()).isEqualTo(EventType.MONEY_DEPOSITED);
        assertThat(history.get(0).getBalanceAfter()).isEqualByComparingTo("100.00");
        assertThat(history.get(1).getBalanceAfter()).isEqualByComparingTo("150.00");
        assertThat(history.get(2).getBalanceAfter()).isEqualByComparingTo("120.00");
    }

    @Test
    void shouldMaintainSequenceOrderingPerAccount() {
        ledgerService.deposit(accountId, new BigDecimal("100.00"), "idem-1");
        ledgerService.deposit(accountId, new BigDecimal("50.00"),  "idem-2");
        ledgerService.deposit(accountId, new BigDecimal("25.00"),  "idem-3");

        var history = ledgerService.getTransactionHistory(accountId);
        assertThat(history.get(0).getSequenceNumber()).isEqualTo(1L);
        assertThat(history.get(1).getSequenceNumber()).isEqualTo(2L);
        assertThat(history.get(2).getSequenceNumber()).isEqualTo(3L);
    }
}