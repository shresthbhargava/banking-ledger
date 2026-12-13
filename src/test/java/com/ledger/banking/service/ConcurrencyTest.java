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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class ConcurrencyTest {

    @Autowired private AccountService accountService;
    @Autowired private LedgerService ledgerService;
    @Autowired private AccountEventRepository eventRepository;
    @Autowired private JdbcTemplate jdbc;

    private UUID alice;

    @BeforeEach
    void setup() {
        TestDatabase.reset(jdbc);
        alice = accountService.createAccount(
                "Alice", AccountType.CHECKING, Currency.USD, false
        ).getAccountId();
        ledgerService.deposit(alice, new BigDecimal("10000.00"), "seed");
    }

    /**
     * 50 concurrent deposits of $100 each.
     * Final balance must be exactly 10000 + (50 * 100) = 15000.
     * If locking is broken, we'll see a lower number (lost updates).
     */
    @Test
    void shouldHandleConcurrentDepositsWithoutLostUpdates() throws Exception {
        int threadCount = 50;
        BigDecimal depositAmount = new BigDecimal("100.00");

        ExecutorService executor = Executors.newFixedThreadPool(10);
        List<Callable<Void>> tasks = new ArrayList<>();

        for (int i = 0; i < threadCount; i++) {
            final String idemKey = "concurrent-dep-" + i;
            tasks.add(() -> {
                ledgerService.deposit(alice, depositAmount, idemKey);
                return null;
            });
        }

        List<Future<Void>> futures = executor.invokeAll(tasks);
        executor.shutdown();
        executor.awaitTermination(30, TimeUnit.SECONDS);

        // Check for exceptions
        for (Future<Void> f : futures) {
            assertThat(f.isDone()).isTrue();
            f.get();   // every deposit has its own key, so every one must succeed
        }

        BigDecimal finalBalance = ledgerService.getBalance(alice);
        BigDecimal expected = new BigDecimal("15000.00");

        System.out.println("Concurrent deposits: expected=" + expected + ", actual=" + finalBalance);
        assertThat(finalBalance).isEqualByComparingTo(expected);
    }

    /**
     * 100 concurrent transfers in both directions between Alice and Bob.
     * Tests for deadlocks. If locking is broken, this test will hang or throw.
     */
    @Test
    void shouldNotDeadlockOnBidirectionalTransfers() throws Exception {
        UUID bob = accountService.createAccount(
                "Bob", AccountType.CHECKING, Currency.USD, false
        ).getAccountId();
        ledgerService.deposit(bob, new BigDecimal("10000.00"), "seed-bob");

        int transferCount = 100;
        ExecutorService executor = Executors.newFixedThreadPool(20);
        List<Callable<Void>> tasks = new ArrayList<>();

        for (int i = 0; i < transferCount; i++) {
            final String idemKey = "txn-" + i;
            if (i % 2 == 0) {
                tasks.add(() -> { ledgerService.transfer(alice, bob, new BigDecimal("10.00"), idemKey); return null; });
            } else {
                tasks.add(() -> { ledgerService.transfer(bob, alice, new BigDecimal("10.00"), idemKey); return null; });
            }
        }

        List<Future<Void>> futures = executor.invokeAll(tasks, 60, TimeUnit.SECONDS);
        executor.shutdown();

        // Verify no deadlocks (all tasks completed within timeout)
        int failures = 0;
        for (Future<Void> f : futures) {
            if (!f.isDone()) fail("Task did not complete — likely deadlocked");
            try { f.get(); } catch (Exception e) { failures++; }
        }

        // Locks are taken in sorted order, so no transfer should be a deadlock victim
        assertThat(failures).isZero();

        // Total money in system must be conserved (20000 = 10000 + 10000)
        BigDecimal total = ledgerService.getBalance(alice).add(ledgerService.getBalance(bob));
        assertThat(total).isEqualByComparingTo("20000.00");
    }

    /**
     * Same idempotency key submitted 20 times at once (a client retrying hard).
     * All 20 calls succeed, but the money moves exactly once: one call applies
     * the deposit and the other 19 get its original result back.
     */
    @Test
    void concurrentRetriesWithSameKeyApplyExactlyOnce() throws Exception {
        int threadCount = 20;
        String sharedIdemKey = "shared-key-test";

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        List<Callable<LedgerService.MovementResult>> tasks = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            tasks.add(() -> ledgerService.deposit(alice, new BigDecimal("100.00"), sharedIdemKey));
        }

        List<Future<LedgerService.MovementResult>> futures = executor.invokeAll(tasks);
        executor.shutdown();

        List<LedgerService.MovementResult> results = new ArrayList<>();
        for (Future<LedgerService.MovementResult> f : futures) {
            results.add(f.get());
        }

        assertThat(results).filteredOn(r -> !r.replayed()).hasSize(1);
        assertThat(results).extracting(LedgerService.MovementResult::transactionId).containsOnly(
                results.get(0).transactionId());
        assertThat(results).allSatisfy(r -> assertThat(r.newBalance()).isEqualByComparingTo("10100.00"));
        assertThat(ledgerService.getBalance(alice)).isEqualByComparingTo("10100.00");
    }
}