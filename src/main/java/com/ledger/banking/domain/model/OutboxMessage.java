package com.ledger.banking.domain.model;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * A message waiting to be published to Kafka (transactional outbox).
 *
 * The row is inserted in the SAME database transaction as the ledger event, so
 * either both exist or neither does. A background poller publishes unsent rows
 * and stamps publishedAt. Delivery is at-least-once: consumers should
 * deduplicate on eventId.
 */
@Entity
@Table(name = "ledger_outbox")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OutboxMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "event_id", nullable = false, unique = true)
    private Long eventId;

    @Column(name = "topic", nullable = false, length = 255)
    private String topic;

    @Column(name = "message_key", nullable = false, length = 255)
    private String messageKey;

    @Column(name = "payload", nullable = false, columnDefinition = "TEXT")
    private String payload;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    public static OutboxMessage create(Long eventId, String topic, String messageKey, String payload) {
        OutboxMessage m = new OutboxMessage();
        m.eventId = eventId;
        m.topic = topic;
        m.messageKey = messageKey;
        m.payload = payload;
        m.createdAt = Instant.now();
        return m;
    }

    public void markPublished() {
        this.publishedAt = Instant.now();
    }
}
