package com.rockfort.fulfillment.worker;

import com.rabbitmq.client.Channel;
import com.rockfort.fulfillment.integration.PaymentGateway;
import com.rockfort.fulfillment.integration.PaymentGateway.ChargeRequest;
import com.rockfort.fulfillment.integration.PaymentGateway.ChargeResult;
import com.rockfort.fulfillment.integration.ProviderUnavailableException;
import com.rockfort.fulfillment.messaging.EventEnvelope;
import com.rockfort.fulfillment.messaging.IdempotencyGuard;
import com.rockfort.fulfillment.messaging.JobRunner;
import com.rockfort.fulfillment.messaging.JobTransaction;
import com.rockfort.fulfillment.messaging.MessagingTopology;
import com.rockfort.fulfillment.order.Order;
import com.rockfort.fulfillment.order.OrderEvents;
import com.rockfort.fulfillment.order.OrderRepository;
import com.rockfort.fulfillment.order.OrderStatus;
import com.rockfort.fulfillment.payment.Payment;
import com.rockfort.fulfillment.payment.PaymentRepository;
import com.rockfort.fulfillment.payment.PaymentService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.UUID;

/**
 * InventoryReserved -> charge the customer.
 * <pre>
 *  tx 1 (short)   create/load the Payment row (attempts++)
 *  no tx          call the provider  (may take seconds; we never hold DB locks over a network call)
 *  tx 2 (short)   apply the result via PaymentService + idempotency marker
 * </pre>
 * Crash between charge and tx 2? The redelivered job calls charge again with the SAME reference
 * (our payment id) – the provider recognises it and returns the existing payment instead of
 * charging twice. Provider down? ProviderUnavailableException -> retry 2s/8s/32s -> DLQ.
 */
@Slf4j
@Component
@Profile("worker")
public class PaymentWorker {

    static final String CONSUMER = "payment";
    private static final String ACTOR = "payment-worker";

    private record Work(UUID paymentId, BigDecimal amount, String currency, String email) {
    }

    private final JobRunner runner;
    private final JobTransaction tx;
    private final IdempotencyGuard idempotency;
    private final OrderRepository orders;
    private final PaymentRepository payments;
    private final PaymentService paymentService;
    private final PaymentGateway gateway;

    public PaymentWorker(JobRunner runner, JobTransaction tx, IdempotencyGuard idempotency, OrderRepository orders,
                         PaymentRepository payments, PaymentService paymentService, PaymentGateway gateway) {
        this.runner = runner;
        this.tx = tx;
        this.idempotency = idempotency;
        this.orders = orders;
        this.payments = payments;
        this.paymentService = paymentService;
        this.gateway = gateway;
    }

    @RabbitListener(queues = MessagingTopology.Q_PAYMENT)
    public void onMessage(Message message, Channel channel) throws IOException {
        runner.run(message, channel, MessagingTopology.Q_PAYMENT, this::handle);
    }

    void handle(EventEnvelope envelope) {
        var event = runner.payload(envelope, OrderEvents.InventoryReservedV1.class, 1);
        if (idempotency.alreadyProcessed(CONSUMER, envelope.eventId())) {
            log.info("Duplicate delivery of {} – payment already handled", envelope.eventId());
            return;
        }

        // tx 1: prepare
        Work work = tx.execute(() -> {
            Order order = orders.findById(event.orderId()).orElseThrow();
            if (order.getStatus() != OrderStatus.INVENTORY_RESERVED) {
                log.info("Order {} is {} – no payment needed", order.getId(), order.getStatus());
                return null;
            }
            Payment p = payments.findByOrderId(order.getId()).orElseGet(() -> {
                Payment np = new Payment();
                np.setOrderId(order.getId());
                np.setProvider(gateway.name());
                np.setAmount(order.getTotalAmount());
                return np;
            });
            if (p.getStatus() != Payment.Status.PENDING) {
                return null; // already decided (e.g. by a webhook)
            }
            p.setAttempts(p.getAttempts() + 1);
            payments.save(p);
            return new Work(p.getId(), p.getAmount(), order.getCurrency(), order.getCustomerEmail());
        });
        if (work == null) {
            tx.run(() -> idempotency.firstTime(CONSUMER, envelope.eventId()));
            return;
        }

        // external call, outside any transaction
        ChargeResult result;
        try {
            result = gateway.charge(new ChargeRequest(work.paymentId(), work.amount(), work.currency(), work.email()));
        } catch (ProviderUnavailableException e) {
            tx.run(() -> payments.findById(work.paymentId()).ifPresent(p -> p.setLastError(e.getMessage())));
            throw e; // -> retry with backoff
        }

        // tx 2: apply
        tx.run(() -> {
            paymentService.applyOutcome(work.paymentId(), result.outcome(), result.providerPaymentId(),
                    result.occurredAt(), result.declineReason(), ACTOR);
            idempotency.firstTime(CONSUMER, envelope.eventId());
        });
    }
}
