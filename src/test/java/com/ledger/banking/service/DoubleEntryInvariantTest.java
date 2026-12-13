package com.ledger.banking.service;

import com.ledger.banking.TestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import com.ledger.banking.domain.model.*;
import com.ledger.banking.repository.AccountEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class DoubleEntryInvariantTest {

    @Autowired private AccountService accountService;
    @Autowired private LedgerService ledgerService;
    @Autowired private AccountEventRepository eventRepository;
    @Autowired private JdbcTemplate jdbc;

    private UUID alice;
    private UUID bob;
    private UUID charlie;

    @BeforeEach
    void setup() {
        TestDatabase.reset(jdbc);

        alice = accountService.createAccount("Alice", AccountType.CHECKING, Currency.USD, false).getAccountId();
        bob   = accountService.createAccount("Bob",   AccountType.CHECKING, Currency.USD, false).getAccountId();
        charlie = accountService.createAccount("Charlie", AccountType.SAVINGS, Currency.USD, false).getAccountId();

        // Seed each account with some money
        ledgerService.deposit(alice,  new BigDecimal("1000.00"), "seed-alice");
        ledgerService.deposit(bob,    new BigDecimal("500.00"),  "seed-bob");
        ledgerService.deposit(charlie, new BigDecimal("300.00"), "seed-charlie");
    }

    @Test
    void shouldTransferMoneyBetweenAccounts() {
        ledgerService.transfer(alice, bob, new BigDecimal("200.00"), "txn-1");

        assertThat(ledgerService.getBalance(alice)).isEqualByComparingTo("800.00");
        assertThat(ledgerService.getBalance(bob)).isEqualByComparingTo("700.00");
    }

    @Test
    void shouldCreateTwoEventsForOneTransferSharingTransactionId() {
        LedgerService.TransferResult result = ledgerService.transfer(
                alice, bob, new BigDecimal("100.00"), "txn-2"
        );

        // Find all events with this transactionId
        List<AccountEvent> txnEvents = eventRepository.findByTransactionId(result.transactionId());
        assertThat(txnEvents).hasSize(2);

        // One should be DEBIT, one should be CREDIT
        long debits = txnEvents.stream().filter(e -> e.getEntryType() == EntryType.DEBIT).count();
        long credits = txnEvents.stream().filter(e -> e.getEntryType() == EntryType.CREDIT).count();
        assertThat(debits).isEqualTo(1);
        assertThat(credits).isEqualTo(1);

        // Both should have the same amount
        assertThat(txnEvents).allMatch(e -> e.getAmount().compareTo(new BigDecimal("100.00")) == 0);
    }

    @Test
    void shouldRejectTransferToSameAccount() {
        assertThatThrownBy(() ->
                ledgerService.transfer(alice, alice, new BigDecimal("50.00"), "txn-self")
        )
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("same account");
    }

    @Test
    void shouldRejectTransferWithInsufficientFunds() {
        assertThatThrownBy(() ->
                ledgerService.transfer(alice, bob, new BigDecimal("10000.00"), "txn-too-much")
        )
                .isInstanceOf(com.ledger.banking.domain.exception.InsufficientFundsException.class);

        // Balances unchanged
        assertThat(ledgerService.getBalance(alice)).isEqualByComparingTo("1000.00");
        assertThat(ledgerService.getBalance(bob)).isEqualByComparingTo("500.00");
    }

    @Test
    void shouldRejectSameTransferKeyUsedForADifferentTransfer() {
        ledgerService.transfer(alice, bob, new BigDecimal("100.00"), "txn-dup");

        // Same key, different destination and amount: a client bug, not a retry
        assertThatThrownBy(() ->
                ledgerService.transfer(alice, charlie, new BigDecimal("50.00"), "txn-dup")
        )
                .isInstanceOf(com.ledger.banking.domain.exception.DuplicateTransactionException.class);

        assertThat(ledgerService.getBalance(alice)).isEqualByComparingTo("900.00");
        assertThat(ledgerService.getBalance(bob)).isEqualByComparingTo("600.00");
        assertThat(ledgerService.getBalance(charlie)).isEqualByComparingTo("300.00");
    }

    @Test
    void transferRetryReturnsTheOriginalResult() {
        LedgerService.TransferResult first =
                ledgerService.transfer(alice, bob, new BigDecimal("100.00"), "txn-retry");
        LedgerService.TransferResult retry =
                ledgerService.transfer(alice, bob, new BigDecimal("100.00"), "txn-retry");

        assertThat(retry.replayed()).isTrue();
        assertThat(retry.transactionId()).isEqualTo(first.transactionId());
        assertThat(retry.fromAccountBalance()).isEqualByComparingTo("900.00");
        assertThat(retry.toAccountBalance()).isEqualByComparingTo("600.00");
        assertThat(eventRepository.findByTransactionId(first.transactionId())).hasSize(2);
        assertThat(ledgerService.getBalance(alice)).isEqualByComparingTo("900.00");
    }

    @Test
    void shouldRejectTransferBetweenDifferentCurrencies() {
        UUID rupeeAccount = accountService.createAccount(
                "Ravi", AccountType.CHECKING, Currency.INR, false).getAccountId();

        assertThatThrownBy(() ->
                ledgerService.transfer(alice, rupeeAccount, new BigDecimal("100.00"), "txn-fx")
        )
                .isInstanceOf(com.ledger.banking.domain.exception.CurrencyMismatchException.class);

        assertThat(ledgerService.getBalance(alice)).isEqualByComparingTo("1000.00");
        assertThat(ledgerService.getBalance(rupeeAccount)).isEqualByComparingTo("0");
    }

    @Test
    void depositIsBalancedByTheExternalAccountOfTheSameCurrency() {
        UUID rupeeAccount = accountService.createAccount(
                "Ravi", AccountType.SAVINGS, Currency.INR, false).getAccountId();

        LedgerService.MovementResult result =
                ledgerService.deposit(rupeeAccount, new BigDecimal("500.00"), "dep-inr");

        List<AccountEvent> legs = eventRepository.findByTransactionId(result.transactionId());
        assertThat(legs).hasSize(2);
        assertThat(legs).extracting(AccountEvent::getAccountId)
                .containsExactlyInAnyOrder(rupeeAccount, ExternalAccount.INR);
    }

    /**
     * THE FUNDAMENTAL DOUBLE-ENTRY INVARIANT TEST.
     *
     * After any sequence of operations, total debits across the entire
     * event store must equal total credits. If this fails, money was
     * created or destroyed — a critical bug.
     */
    @Test
    void totalDebitsMustEqualTotalCreditsAcrossEntireLedger() {
        // Perform a variety of operations
        ledgerService.transfer(alice, bob, new BigDecimal("150.00"), "txn-a");
        ledgerService.transfer(bob, charlie, new BigDecimal("75.00"), "txn-b");
        ledgerService.deposit(charlie, new BigDecimal("25.00"), "dep-1");
        ledgerService.withdraw(alice, new BigDecimal("50.00"), "wd-1");
        ledgerService.transfer(charlie, alice, new BigDecimal("100.00"), "txn-c");
        UUID rupeeAccount = accountService.createAccount(
                "Ravi", AccountType.SAVINGS, Currency.INR, false).getAccountId();
        ledgerService.deposit(rupeeAccount, new BigDecimal("700.00"), "dep-inr");
        ledgerService.withdraw(rupeeAccount, new BigDecimal("200.00"), "wd-inr");

        // Load ALL events in the system
        List<AccountEvent> allEvents = eventRepository.findAll();

        BigDecimal totalDebits = BigDecimal.ZERO;
        BigDecimal totalCredits = BigDecimal.ZERO;

        for (AccountEvent event : allEvents) {
            // Skip non-financial events (none in our system so far, but be defensive)
            if (event.getEventType() == EventType.ACCOUNT_CREATED
                    || event.getEventType() == EventType.SNAPSHOT_RECORDED) {
                continue;
            }
            if (event.getEntryType() == EntryType.DEBIT) {
                totalDebits = totalDebits.add(event.getAmount());
            } else {
                totalCredits = totalCredits.add(event.getAmount());
            }
        }

        System.out.println("Total debits:  " + totalDebits);
        System.out.println("Total credits: " + totalCredits);

        assertThat(totalDebits).isEqualByComparingTo(totalCredits);
    }

    /**
     * Conservation of money: total of all account balances must equal
     * total deposits minus total withdrawals across the system.
     */
    @Test
    void shouldConserveTotalMoneyInSystem() {
        // Initial state: 1000 + 500 + 300 = 1800 total
        BigDecimal initialTotal = ledgerService.getBalance(alice)
                .add(ledgerService.getBalance(bob))
                .add(ledgerService.getBalance(charlie));
        assertThat(initialTotal).isEqualByComparingTo("1800.00");

        // Transfers don't change total money — they just move it
        ledgerService.transfer(alice, bob, new BigDecimal("200.00"), "t1");
        ledgerService.transfer(bob, charlie, new BigDecimal("100.00"), "t2");
        ledgerService.transfer(charlie, alice, new BigDecimal("50.00"), "t3");

        BigDecimal afterTransfers = ledgerService.getBalance(alice)
                .add(ledgerService.getBalance(bob))
                .add(ledgerService.getBalance(charlie));
        assertThat(afterTransfers).isEqualByComparingTo("1800.00");

        // Deposits add money
        ledgerService.deposit(alice, new BigDecimal("100.00"), "d1");
        BigDecimal afterDeposit = ledgerService.getBalance(alice)
                .add(ledgerService.getBalance(bob))
                .add(ledgerService.getBalance(charlie));
        assertThat(afterDeposit).isEqualByComparingTo("1900.00");

        // Withdrawals remove money
        ledgerService.withdraw(bob, new BigDecimal("50.00"), "w1");
        BigDecimal afterWithdrawal = ledgerService.getBalance(alice)
                .add(ledgerService.getBalance(bob))
                .add(ledgerService.getBalance(charlie));
        assertThat(afterWithdrawal).isEqualByComparingTo("1850.00");
    }
}