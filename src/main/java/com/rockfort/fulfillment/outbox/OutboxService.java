package com.rockfort.fulfillment.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * TRANSACTIONAL OUTBOX – the "write" half.
 * <p>
 * Problem it solves ("dual write"): if we saved the order and then published to RabbitMQ
 * directly, a crash between the two would leave an order without an event (lost work), and
 * publishing first could announce an order whose DB transaction then rolls back.
 * <p>
 * Solution: the event is just another row, inserted in the SAME database transaction as the
 * business change. Both commit or neither does. A relay (step 5) publishes the rows later.
 */
@Service
public class OutboxService {

    private final EntityManager entityManager;
    private final ObjectMapper objectMapper;

    public OutboxService(EntityManager entityManager, ObjectMapper objectMapper) {
        this.entityManager = entityManager;
        this.objectMapper = objectMapper;
    }

    /** MANDATORY: refuses to run without the caller's business transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public OutboxEvent append(String aggregateType, UUID aggregateId, String eventType, int eventVersion,
                              UUID organizationId, UUID correlationId, Object payload) {
        OutboxEvent e = new OutboxEvent();
        e.setId(UUID.randomUUID());
        e.setAggregateType(aggregateType);
        e.setAggregateId(aggregateId);
        e.setEventType(eventType);
        e.setEventVersion(eventVersion);
        e.setOrganizationId(organizationId);
        e.setCorrelationId(correlationId);
        e.setPayload(toJson(payload));
        e.setCreatedAt(Instant.now());
        entityManager.persist(e);
        return e;
    }

    private String toJson(Object payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Event payload not serializable", ex);
        }
    }
}
