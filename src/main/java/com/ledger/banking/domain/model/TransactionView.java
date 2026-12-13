package com.ledger.banking.domain.model;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "transaction_view")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@EqualsAndHashCode(of = "viewId")
public class TransactionView {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "view_id")
    private Long viewId;

    @Column(name = "event_id", nullable = false, unique = true)
    private Long eventId;

    @Column(name = "account_id", columnDefinition = "UUID", nullable = false)
    private UUID accountId;

    @Column(name = "transaction_id", columnDefinition = "UUID", nullable = false)
    private UUID transactionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 50)
    private EventType eventType;

    @Enumerated(EnumType.STRING)
    @Column(name = "entry_type", nullable = false, length = 10)
    private EntryType entryType;

    @Column(name = "amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(name = "balance_after", nullable = false, precision = 19, scale = 4)
    private BigDecimal balanceAfter;

    @Column(name = "counterparty_account_id", columnDefinition = "UUID")
    private UUID counterpartyAccountId;

    @Column(name = "description", length = 500)
    private String description;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "owner_name", nullable = false, length = 255)
    private String ownerName;

    /**
     * Factory method — converts a raw AccountEvent into a clean TransactionView row.
     * This is where we extract data from event_data JSON and put it into proper columns.
     */
    public static TransactionView from(AccountEvent event, String ownerName,
                                       UUID counterparty, String description) {
        TransactionView v = new TransactionView();
        v.eventId = event.getEventId();
        v.accountId = event.getAccountId();
        v.transactionId = event.getTransactionId();
        v.eventType = event.getEventType();
        v.entryType = event.getEntryType();
        v.amount = event.getAmount();
        v.balanceAfter = event.getBalanceAfter();
        v.counterpartyAccountId = counterparty;
        v.description = description;
        v.createdAt = event.getCreatedAt();
        v.ownerName = ownerName;
        return v;
    }
}