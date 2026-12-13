package com.ledger.banking.service;

import com.ledger.banking.domain.exception.AccountNotFoundException;
import com.ledger.banking.domain.model.*;
import com.ledger.banking.repository.AccountRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.*;
import java.util.UUID;
@SpringBootTest
@ActiveProfiles("test")
class AccountServiceIntegrationTest {

    @Autowired
    private AccountService accountService;

    @Autowired
    private AccountRepository accountRepository;

    @Test
    void shouldCreateAccountSuccessfully() {
        // Given & When
        Account account = accountService.createAccount(
                "Alice Johnson", AccountType.CHECKING, Currency.USD, false
        );

        // Then
        assertThat(account.getAccountId()).isNotNull();
        assertThat(account.getOwnerName()).isEqualTo("Alice Johnson");
        assertThat(account.getAccountType()).isEqualTo(AccountType.CHECKING);
        assertThat(account.getCurrency()).isEqualTo(Currency.USD);
        assertThat(account.getOverdraftEnabled()).isFalse();
        assertThat(account.getCurrentVersion()).isEqualTo(0L);
        assertThat(account.getCreatedAt()).isNotNull();

        // Verify it's persisted
        Account found = accountRepository.findById(account.getAccountId()).orElseThrow();
        assertThat(found.getOwnerName()).isEqualTo("Alice Johnson");
    }

    @Test
    void shouldThrowWhenAccountNotFound() {
        assertThatThrownBy(() -> accountService.getAccount(UUID.randomUUID()))
                .isInstanceOf(AccountNotFoundException.class)
                .hasMessageContaining("Account not found");
    }
}