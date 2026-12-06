package com.rockfort.fulfillment.payment;

import com.rockfort.fulfillment.integration.PaymentGateway.Outcome;
import com.rockfort.fulfillment.order.Order;
import com.rockfort.fulfillment.order.OrderEvents;
import com.rockfort.fulfillment.order.OrderLifecycle;
import com.rockfort.fulfillment.order.OrderRepository;
import com.rockfort.fulfillment.order.OrderStatus;
import com.rockfort.fulfillment.outbox.EventTypes;
import com.rockfort.fulfillment.outbox.OutboxService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * The ONE place where a provider's answer about a payment is applied – whether it came from the
 * synchronous charge call, a webhook, or the status poller (step 8). Rules:
 * <ul>
 *   <li>row lock (SELECT FOR UPDATE): worker and webhook cannot apply results at the same time</li>
 *   <li>a decided payment (CONFIRMED/FAILED/REFUNDED) never changes again -> duplicate and late
 *       webhooks are harmless</li>
 *   <li>an event older than the newest one already applied is ignored (out-of-order delivery)</li>
 *   <li>if the money arrives for an order that was cancelled meanwhile -> request a refund</li>
 * </ul>
 */
@Slf4j
@Service
public class PaymentService {

    private final PaymentRepository payments;
    private final OrderRepository orders;
    private final OrderLifecycle lifecycle;
    private final OutboxService outbox;

    public PaymentService(PaymentRepository payments, OrderRepository orders, OrderLifecycle lifecycle,
                          OutboxService outbox) {
        this.payments = payments;
        this.orders = orders;
        this.lifecycle = lifecycle;
        this.outbox = outbox;
    }

    /** @return true if the outcome changed something, false if it was stale/duplicate */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean applyOutcome(UUID paymentId, Outcome outcome, String providerPaymentId, Instant occurredAt,
                                String reason, String actor) {
        Payment p = payments.lockById(paymentId).orElse(null);
        if (p == null) {
            log.warn("Payment {} not found – ignoring {} from {}", paymentId, outcome, actor);
            return false;
        }
        if (p.getStatus().isDecided()) {
            log.info("Payment {} already {} – ignoring {} from {}", paymentId, p.getStatus(), outcome, actor);
            return false;
        }
        if (occurredAt != null && p.getLastEventAt() != null && occurredAt.isBefore(p.getLastEventAt())) {
            log.info("Payment {}: stale {} event ({} < {}) from {} ignored", paymentId, outcome, occurredAt,
                    p.getLastEventAt(), actor);
            return false;
        }
        if (providerPaymentId != null) p.setProviderPaymentId(providerPaymentId);
        if (occurredAt != null) p.setLastEventAt(occurredAt);

        Order order = orders.findById(p.getOrderId()).orElseThrow();
        switch (outcome) {
            case PENDING -> log.info("Payment {} pending at provider, waiting for webhook", paymentId);
            case SUCCEEDED -> {
                p.setStatus(Payment.Status.CONFIRMED);
                if (order.getStatus() == OrderStatus.INVENTORY_RESERVED) {
                    lifecycle.transition(order, OrderStatus.PAYMENT_CONFIRMED, "payment " + p.getProviderPaymentId(), actor);
                    outbox.append("Order", order.getId(), EventTypes.PAYMENT_CONFIRMED, 1, order.getOrganizationId(),
                            order.getCorrelationId(), new OrderEvents.PaymentConfirmedV1(order.getId(), p.getId(),
                                    p.getProviderPaymentId(), p.getAmount()));
                } else {
                    // money arrived, but the order was cancelled/failed in the meantime -> give it back
                    log.warn("Payment {} succeeded but order {} is {} – requesting refund", paymentId, order.getId(),
                            order.getStatus());
                    outbox.append("Order", order.getId(), EventTypes.PAYMENT_REFUND_REQUESTED, 1,
                            order.getOrganizationId(), order.getCorrelationId(),
                            new OrderEvents.PaymentRefundRequestedV1(order.getId(), p.getId(),
                                    "order already " + order.getStatus()));
                }
            }
            case DECLINED -> {
                p.setStatus(Payment.Status.FAILED);
                p.setLastError(reason);
                if (order.getStatus() == OrderStatus.INVENTORY_RESERVED) {
                    OrderStatus previous = order.getStatus();
                    String why = "payment declined: " + reason;
                    lifecycle.transition(order, OrderStatus.FAILED, why, actor);
                    outbox.append("Order", order.getId(), EventTypes.ORDER_FAILED, 1, order.getOrganizationId(),
                            order.getCorrelationId(), new OrderEvents.OrderFailedV1(order.getId(), previous, why));
                }
            }
        }
        return true;
    }

    /** CONFIRMED -> REFUNDED exactly once. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean markRefunded(UUID paymentId) {
        return payments.changeStatus(paymentId, Payment.Status.CONFIRMED, Payment.Status.REFUNDED, Instant.now()) == 1;
    }
}
