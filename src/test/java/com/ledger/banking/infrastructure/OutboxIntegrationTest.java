package com.ledger.banking.infrastructure;

import com.ledger.banking.TestDatabase;
import com.ledger.banking.domain.exception.InsufficientFundsException;
import com.ledger.banking.domain.model.AccountType;
import com.ledger.banking.domain.model.Currency;
import com.ledger.banking.infrastructure.kafka.KafkaEventPublisher;
import com.ledger.banking.repository.OutboxMessageRepository;
import com.ledger.banking.repository.TransactionViewRepository;
import com.ledger.banking.service.AccountService;
import com.ledger.banking.service.LedgerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * The outbox and read model are written in the same transaction as the events,
 * and the publisher only marks rows sent after Kafka acknowledges them.
 */
@SpringBootTest
@ActiveProfiles("test")
class OutboxIntegrationTest {

    @Autowired private AccountService accountService;
    @Autowired private LedgerService ledgerService;
    @Autowired private OutboxMessageRepository outboxRepository;
    @Autowired private TransactionViewRepository viewRepository;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private JdbcTemplate jdbc;

    private UUID alice;
    private UUID bob;

    @BeforeEach
    void setup() {
        TestDatabase.reset(jdbc);
        alice = accountService.createAccount("Alice", AccountType.CHECKING, Currency.USD, false).getAccountId();
        bob = accountService.createAccount("Bob", AccountType.CHECKING, Currency.USD, false).getAccountId();
    }

    @Test
    void everyEventGetsAnOutboxRowAndAReadModelRowInTheSameTransaction() {
        ledgerService.deposit(alice, new BigDecimal("100.00"), "dep-1");      // 2 events
        ledgerService.transfer(alice, bob, new BigDecimal("40.00"), "txn-1"); // 2 events

        assertThat(outboxRepository.count()).isEqualTo(4);
        assertThat(outboxRepository.countByPublishedAtIsNull()).isEqualTo(4);
        assertThat(viewRepository.count()).isEqualTo(4);
    }

    @Test
    void aRejectedOperationLeavesNoOutboxRows() {
        assertThatThrownBy(() -> ledgerService.withdraw(alice, new BigDecimal("1.00"), "wd-too-much"))
                .isInstanceOf(InsufficientFundsException.class);

        assertThat(outboxRepository.count()).isZero();
        assertThat(viewRepository.count()).isZero();
    }

    @Test
    void aRetryDoesNotWriteMoreOutboxRows() {
        ledgerService.deposit(alice, new BigDecimal("100.00"), "dep-retry");
        ledgerService.deposit(alice, new BigDecimal("100.00"), "dep-retry");

        assertThat(outboxRepository.count()).isEqualTo(2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void publisherMarksRowsSentOnlyAfterKafkaAcknowledges() {
        ledgerService.deposit(alice, new BigDecimal("100.00"), "dep-1");
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture((SendResult<String, String>) null));

        new KafkaEventPublisher(outboxRepository, kafka, transactionTemplate, 100).publishPending();

        verify(kafka, times(2)).send(eq("ledger-events"), anyString(), anyString());
        assertThat(outboxRepository.countByPublishedAtIsNull()).isZero();
    }

    @Test
    @SuppressWarnings("unchecked")
    void whenKafkaIsDownRowsStayUnsentForTheNextPoll() {
        ledgerService.deposit(alice, new BigDecimal("100.00"), "dep-1");
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker down")));

        new KafkaEventPublisher(outboxRepository, kafka, transactionTemplate, 100).publishPending();

        assertThat(outboxRepository.countByPublishedAtIsNull()).isEqualTo(2);
    }
}
