package com.rockfort.fulfillment.worker;

import com.rabbitmq.client.Channel;
import com.rockfort.fulfillment.inventory.InventoryService;
import com.rockfort.fulfillment.messaging.EventEnvelope;
import com.rockfort.fulfillment.messaging.IdempotencyGuard;
import com.rockfort.fulfillment.messaging.JobRunner;
import com.rockfort.fulfillment.messaging.JobTransaction;
import com.rockfort.fulfillment.messaging.MessagingTopology;
import com.rockfort.fulfillment.order.Reservation;
import com.rockfort.fulfillment.order.ReservationRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Instant;
import java.util.UUID;

/**
 * COMPENSATING TRANSACTIONS. OrderCancelled / OrderFailed -> undo the side effects of the
 * steps that already succeeded:
 * <ul>
 *   <li>release every still-RESERVED reservation back to available stock</li>
 *   <li>refund a confirmed payment (added with the payment integration, step 7)</li>
 * </ul>
 * Idempotent twice over: the processed_messages marker, and the compare-and-set on the
 * reservation status (RESERVED -> RELEASED succeeds only once per reservation).
 */
@Slf4j
@Component
@Profile("worker")
public class CompensationWorker {

    static final String CONSUMER = "compensation";
    private static final String ACTOR = "compensation-worker";

    private final JobRunner runner;
    private final JobTransaction tx;
    private final IdempotencyGuard idempotency;
    private final ReservationRepository reservations;
    private final InventoryService inventory;

    public CompensationWorker(JobRunner runner, JobTransaction tx, IdempotencyGuard idempotency,
                              ReservationRepository reservations, InventoryService inventory) {
        this.runner = runner;
        this.tx = tx;
        this.idempotency = idempotency;
        this.reservations = reservations;
        this.inventory = inventory;
    }

    @RabbitListener(queues = MessagingTopology.Q_COMPENSATION)
    public void onMessage(Message message, Channel channel) throws IOException {
        runner.run(message, channel, MessagingTopology.Q_COMPENSATION, this::handle);
    }

    void handle(EventEnvelope envelope) {
        UUID orderId = envelope.aggregateId();
        tx.run(() -> {
            if (!idempotency.firstTime(CONSUMER, envelope.eventId())) {
                log.info("Duplicate delivery of {} – already compensated", envelope.eventId());
                return;
            }
            int released = 0;
            for (Reservation r : reservations.findByOrderIdAndStatus(orderId, Reservation.Status.RESERVED)) {
                if (reservations.changeStatus(r.getId(), Reservation.Status.RESERVED,
                        Reservation.Status.RELEASED, Instant.now()) == 1) {
                    inventory.release(r.getWarehouseId(), r.getProductId(), r.getQuantity(), orderId,
                            "compensation: " + envelope.eventType(), ACTOR);
                    released++;
                }
            }
            log.info("Compensated order {} after {}: released {} reservation(s)", orderId, envelope.eventType(), released);
        });
    }
}
