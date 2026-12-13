package com.ledger.banking.domain.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "account_events")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@EqualsAndHashCode(of = "eventId")
@ToString(of = {"eventId", "accountId", "eventType", "amount", "entryType"})
public class AccountEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "event_id")
    private Long eventId;

    @Column(name = "account_id", columnDefinition = "UUID", nullable = false)
    private UUID accountId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 50)
    private EventType eventType;

    @Column(name = "transaction_id", columnDefinition = "UUID", nullable = false)
    private UUID transactionId;

    @Column(name = "amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(name = "entry_type", nullable = false, length = 10)
    private EntryType entryType;

    @Column(name = "balance_after", nullable = false, precision = 19, scale = 4)
    private BigDecimal balanceAfter;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "event_data", columnDefinition = "jsonb", nullable = false)
    private Map<String, Object> eventData;

    @Column(name = "idempotency_key", nullable = false, unique = true, length = 255)
    private String idempotencyKey;

    @Column(name = "sequence_number", nullable = false)
    private Long sequenceNumber;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    // ---------- Factory method ----------
    public static AccountEvent create(
            UUID accountId,
            EventType eventType,
            UUID transactionId,
            BigDecimal amount,
            EntryType entryType,
            BigDecimal balanceAfter,
            String idempotencyKey,
            Long sequenceNumber,
            Map<String, Object> eventData
    ) {
        AccountEvent event = new AccountEvent();
        event.accountId = accountId;
        event.eventType = eventType;
        event.transactionId = transactionId;
        event.amount = amount;
        event.entryType = entryType;
        event.balanceAfter = balanceAfter;
        event.idempotencyKey = idempotencyKey;
        event.sequenceNumber = sequenceNumber;
        event.eventData = eventData != null ? eventData : Map.of();
        event.createdAt = Instant.now();
        return event;
    }
}