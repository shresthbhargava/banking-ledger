package com.ledger.banking.service;

import com.ledger.banking.domain.exception.AccountNotFoundException;
import com.ledger.banking.domain.model.*;
import com.ledger.banking.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AccountService {

    private final AccountRepository accountRepository;

    @Transactional
    public Account createAccount(String ownerName, AccountType accountType,
                                 Currency currency, boolean overdraftEnabled) {
        if (accountType == AccountType.EXTERNAL) {
            // EXTERNAL accounts are system accounts seeded by the migrations,
            // one per currency. Letting clients create more would break that.
            throw new IllegalArgumentException("EXTERNAL accounts cannot be created through the API");
        }
        Account account = Account.create(ownerName, accountType, currency, overdraftEnabled);
        return accountRepository.save(account);
    }

    @Transactional(readOnly = true)
    public Account getAccount(UUID accountId) {
        return accountRepository.findById(accountId)
                .orElseThrow(() -> new AccountNotFoundException(
                        "Account not found: " + accountId));
    }
}
