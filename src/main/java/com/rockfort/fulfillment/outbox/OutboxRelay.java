package com.rockfort.fulfillment.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rockfort.fulfillment.messaging.EventEnvelope;
import com.rockfort.fulfillment.messaging.MessagingTopology;
import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * TRANSACTIONAL OUTBOX – the "publish" half.
 * <p>
 * Runs on every API instance every {@code app.outbox.poll-interval}:
 * <ol>
 *   <li>claim up to N unpublished rows with {@code FOR UPDATE SKIP LOCKED}: rows locked by
 *       another instance are skipped, so instances share the work and never publish the same
 *       row at the same time – no leader election needed</li>
 *   <li>publish each to RabbitMQ and wait for the broker's publisher CONFIRM (= the broker has
 *       safely stored the message)</li>
 *   <li>mark confirmed rows as published; failed ones keep published_at = NULL and are retried
 *       on the next tick</li>
 * </ol>
 * Guarantee: AT-LEAST-ONCE. If we crash after the broker confirmed but before our commit, the
 * row is published again on restart. That is why every consumer is idempotent (step 6).
 */
@Slf4j
@Component
@Profile("api")
public class OutboxRelay {

    private static final String CLAIM_SQL = """
            SELECT * FROM outbox_events
             WHERE published_at IS NULL
             ORDER BY created_at
             LIMIT :limit
             FOR UPDATE SKIP LOCKED
            """;

    private final EntityManager em;
    private final RabbitTemplate rabbit;
    private final TransactionTemplate tx;
    private final ObjectMapper objectMapper;
    private final int batchSize;

    public OutboxRelay(EntityManager em, RabbitTemplate rabbit, TransactionTemplate tx, ObjectMapper objectMapper,
                       @Value("${app.outbox.batch-size:100}") int batchSize) {
        this.em = em;
        this.rabbit = rabbit;
        this.tx = tx;
        this.objectMapper = objectMapper;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval:500ms}")
    public void relay() {
        int published;
        do {
            published = tx.execute(status -> publishBatch());
        } while (published == batchSize); // backlog? keep draining without waiting for the next tick
    }

    /** @return number of rows successfully published in this batch */
    @SuppressWarnings("unchecked")
    int publishBatch() {
        List<OutboxEvent> batch = em.createNativeQuery(CLAIM_SQL, OutboxEvent.class)
                .setParameter("limit", batchSize)
                .getResultList();
        if (batch.isEmpty()) {
            return 0;
        }

        // send everything first, then wait for confirms (much faster than send+wait one by one)
        Map<OutboxEvent, CorrelationData> inFlight = new LinkedHashMap<>();
        for (OutboxEvent event : batch) {
            try {
                CorrelationData cd = new CorrelationData(event.getId().toString());
                rabbit.send(MessagingTopology.EVENTS_EXCHANGE, event.getEventType(), toMessage(event), cd);
                inFlight.put(event, cd);
            } catch (Exception e) {
                markFailed(event, e.getMessage());
            }
        }

        int ok = 0;
        Instant now = Instant.now();
        for (var entry : inFlight.entrySet()) {
            OutboxEvent event = entry.getKey();
            try {
                var confirm = entry.getValue().getFuture().get(5, TimeUnit.SECONDS);
                if (confirm.isAck()) {
                    event.setPublishedAt(now);
                    ok++;
                } else {
                    markFailed(event, "broker nack: " + confirm.getReason());
                }
            } catch (Exception e) {
                markFailed(event, "no confirm: " + e.getMessage());
            }
        }
        if (ok < batch.size()) {
            log.warn("Outbox relay: published {}/{} events, the rest will be retried", ok, batch.size());
        } else {
            log.debug("Outbox relay: published {} events", ok);
        }
        return ok; // dirty checking writes published_at / attempts on commit
    }

    private void markFailed(OutboxEvent event, String error) {
        event.setPublishAttempts(event.getPublishAttempts() + 1);
        event.setLastError(error == null ? "unknown" : error.substring(0, Math.min(error.length(), 500)));
    }

    private Message toMessage(OutboxEvent e) throws Exception {
        EventEnvelope envelope = new EventEnvelope(e.getId(), e.getEventType(), e.getEventVersion(), e.getCreatedAt(),
                e.getCorrelationId(), e.getOrganizationId(), e.getAggregateType(), e.getAggregateId(),
                objectMapper.readTree(e.getPayload()));

        MessageProperties props = new MessageProperties();
        props.setMessageId(e.getId().toString());          // consumers de-duplicate on this
        props.setCorrelationId(e.getCorrelationId().toString());
        props.setType(e.getEventType());
        props.setHeader("x-event-version", e.getEventVersion());
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setDeliveryMode(MessageDeliveryMode.PERSISTENT); // survives a broker restart
        props.setTimestamp(Date.from(e.getCreatedAt()));
        return new Message(objectMapper.writeValueAsBytes(envelope), props);
    }
}
