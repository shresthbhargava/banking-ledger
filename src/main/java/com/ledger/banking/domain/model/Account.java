package com.ledger.banking.domain.model;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "accounts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@EqualsAndHashCode(of = "accountId")
@ToString(of = {"accountId", "ownerName", "accountType", "currency"})
public class Account {

    @Id
    @Column(name = "account_id", columnDefinition = "UUID")
    private UUID accountId;

    @Column(name = "owner_name", nullable = false, length = 255)
    private String ownerName;

    @Enumerated(EnumType.STRING)
    @Column(name = "account_type", nullable = false, length = 50)
    private AccountType accountType;

    @Enumerated(EnumType.STRING)
    @Column(name = "currency", nullable = false, length = 3)
    private Currency currency;

    @Column(name = "overdraft_enabled", nullable = false)
    private Boolean overdraftEnabled;

    @Version
    @Column(name = "current_version", nullable = false)
    private Long currentVersion;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    // --- Factory method (creates new accounts) ---
    public static Account create(String ownerName, AccountType accountType,
                                 Currency currency, boolean overdraftEnabled) {
        Account account = new Account();
        account.accountId = UUID.randomUUID();
        account.ownerName = ownerName;
        account.accountType = accountType;
        account.currency = currency;
        account.overdraftEnabled = overdraftEnabled;
        account.createdAt = Instant.now();
        return account;
    }
}