package com.rockfort.fulfillment.messaging;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * IDEMPOTENT CONSUMER.
 * <p>
 * Records "consumer X has processed message Y" in the SAME transaction as the consumer's side
 * effects. So either both the side effects and the marker are committed, or neither is:
 * <ul>
 *   <li>crash before commit -> nothing committed, the redelivered message is processed normally</li>
 *   <li>crash after commit, before ack -> redelivered message finds the marker and is skipped</li>
 * </ul>
 * If two workers get the same message at the same time, the second INSERT waits for the first
 * transaction (primary-key lock) and then inserts nothing -> it skips.
 */
@Component
public class IdempotencyGuard {

    private final EntityManager em;

    public IdempotencyGuard(EntityManager em) {
        this.em = em;
    }

    /** @return true the first time this consumer sees this message id, false for duplicates */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean firstTime(String consumer, UUID messageId) {
        int inserted = em.createNativeQuery("""
                        INSERT INTO processed_messages (consumer, message_id)
                        VALUES (:consumer, :messageId)
                        ON CONFLICT DO NOTHING
                        """)
                .setParameter("consumer", consumer)
                .setParameter("messageId", messageId)
                .executeUpdate();
        return inserted == 1;
    }

    /**
     * Read-only check for jobs that call an external provider: they cannot insert the marker up
     * front (a crash during the provider call would then skip the retry), so they check first and
     * insert the marker together with the final result.
     */
    @Transactional(propagation = Propagation.SUPPORTS)
    public boolean alreadyProcessed(String consumer, UUID messageId) {
        Number n = (Number) em.createNativeQuery(
                        "SELECT count(*) FROM processed_messages WHERE consumer = :c AND message_id = :m")
                .setParameter("c", consumer)
                .setParameter("m", messageId)
                .getSingleResult();
        return n.intValue() > 0;
    }
}
