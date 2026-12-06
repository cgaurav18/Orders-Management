package com.rockfort.fulfillment.worker;

import com.rabbitmq.client.Channel;
import com.rockfort.fulfillment.integration.PaymentGateway;
import com.rockfort.fulfillment.inventory.InventoryService;
import com.rockfort.fulfillment.messaging.EventEnvelope;
import com.rockfort.fulfillment.messaging.JobRunner;
import com.rockfort.fulfillment.messaging.JobTransaction;
import com.rockfort.fulfillment.messaging.MessagingTopology;
import com.rockfort.fulfillment.order.Reservation;
import com.rockfort.fulfillment.order.ReservationRepository;
import com.rockfort.fulfillment.payment.Payment;
import com.rockfort.fulfillment.payment.PaymentRepository;
import com.rockfort.fulfillment.payment.PaymentService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Instant;
import java.util.UUID;

/**
 * COMPENSATING TRANSACTIONS. OrderCancelled / OrderFailed / PaymentRefundRequested -> undo the
 * steps that already succeeded:
 * <ol>
 *   <li>release every still-RESERVED reservation back to available stock (own short tx)</li>
 *   <li>refund a CONFIRMED payment: provider call (outside tx), then CONFIRMED -> REFUNDED</li>
 * </ol>
 * No processed_messages marker is needed here: both steps are NATURALLY idempotent thanks to
 * compare-and-set on status (RESERVED->RELEASED and CONFIRMED->REFUNDED succeed only once), and
 * the provider refund is idempotent by our payment id. If the refund call fails, the job is
 * retried – the release step then simply finds nothing left to release.
 */
@Slf4j
@Component
@Profile("worker")
public class CompensationWorker {

    private static final String ACTOR = "compensation-worker";

    private final JobRunner runner;
    private final JobTransaction tx;
    private final ReservationRepository reservations;
    private final InventoryService inventory;
    private final PaymentRepository payments;
    private final PaymentService paymentService;
    private final PaymentGateway gateway;

    public CompensationWorker(JobRunner runner, JobTransaction tx, ReservationRepository reservations,
                              InventoryService inventory, PaymentRepository payments, PaymentService paymentService,
                              PaymentGateway gateway) {
        this.runner = runner;
        this.tx = tx;
        this.reservations = reservations;
        this.inventory = inventory;
        this.payments = payments;
        this.paymentService = paymentService;
        this.gateway = gateway;
    }

    @RabbitListener(queues = MessagingTopology.Q_COMPENSATION)
    public void onMessage(Message message, Channel channel) throws IOException {
        runner.run(message, channel, MessagingTopology.Q_COMPENSATION, this::handle);
    }

    void handle(EventEnvelope envelope) {
        UUID orderId = envelope.aggregateId();

        // 1. stock back
        int released = tx.execute(() -> {
            int n = 0;
            for (Reservation r : reservations.findByOrderIdAndStatus(orderId, Reservation.Status.RESERVED)) {
                if (reservations.changeStatus(r.getId(), Reservation.Status.RESERVED,
                        Reservation.Status.RELEASED, Instant.now()) == 1) {
                    inventory.release(r.getWarehouseId(), r.getProductId(), r.getQuantity(), orderId,
                            "compensation: " + envelope.eventType(), ACTOR);
                    n++;
                }
            }
            return n;
        });

        // 2. money back
        Payment confirmed = tx.execute(() -> payments.findByOrderId(orderId)
                .filter(p -> p.getStatus() == Payment.Status.CONFIRMED).orElse(null));
        boolean refunded = false;
        if (confirmed != null) {
            gateway.refund(confirmed.getId(), confirmed.getProviderPaymentId(), confirmed.getAmount()); // may throw -> retry
            refunded = tx.execute(() -> paymentService.markRefunded(confirmed.getId()));
        }
        log.info("Compensated order {} after {}: released {} reservation(s){}", orderId, envelope.eventType(),
                released, refunded ? ", payment refunded" : "");
    }
}
