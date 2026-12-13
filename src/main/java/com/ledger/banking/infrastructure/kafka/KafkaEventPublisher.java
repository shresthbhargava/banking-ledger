package com.ledger.banking.infrastructure.kafka;

import com.ledger.banking.domain.model.OutboxMessage;
import com.ledger.banking.repository.OutboxMessageRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Publishes the transactional outbox to Kafka (the "relay").
 *
 * Why not send to Kafka right after the database commit? Because the app can
 * crash, or Kafka can be down, between the commit and the send, and that event
 * is then never published. Instead, appendEvent writes an outbox row in the
 * same transaction as the event, and this poller sends unpublished rows.
 *
 * Guarantees: at-least-once. If the app dies after Kafka accepted a message
 * but before published_at commits, that message is sent again. Consumers must
 * deduplicate on eventId. Ordering per account holds because the message key
 * is the account id (one partition per key) and rows are sent in id order.
 *
 * Turned off in tests with ledger.outbox.publisher.enabled=false.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "ledger.outbox.publisher.enabled", havingValue = "true", matchIfMissing = true)
public class KafkaEventPublisher {

    private final OutboxMessageRepository outboxRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final TransactionTemplate transactionTemplate;
    private final int batchSize;

    public KafkaEventPublisher(OutboxMessageRepository outboxRepository,
                               KafkaTemplate<String, String> kafkaTemplate,
                               TransactionTemplate transactionTemplate,
                               @Value("${ledger.outbox.batch-size:100}") int batchSize) {
        this.outboxRepository = outboxRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.transactionTemplate = transactionTemplate;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${ledger.outbox.poll-interval-ms:1000}")
    public void publishPending() {
        try {
            Integer sent;
            do {
                sent = transactionTemplate.execute(status -> publishBatch());
            } while (sent != null && sent == batchSize);   // drain a backlog without waiting
        } catch (Exception e) {
            // The batch rolled back, so its rows stay unpublished and are retried
            // on the next poll. Nothing is lost.
            log.warn("Outbox publish failed, will retry: {}", e.getMessage());
        }
    }

    /**
     * Runs in one transaction: lock a batch, send each message and wait for
     * Kafka's acknowledgement, then mark the batch published.
     */
    private int publishBatch() {
        List<OutboxMessage> batch = outboxRepository.lockNextUnpublished(batchSize);
        for (OutboxMessage message : batch) {
            try {
                kafkaTemplate.send(message.getTopic(), message.getMessageKey(), message.getPayload())
                        .get(10, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException("Kafka send failed for outbox id " + message.getId(), e);
            }
            message.markPublished();
        }
        if (!batch.isEmpty()) {
            log.debug("Published {} outbox messages", batch.size());
        }
        return batch.size();
    }
}
