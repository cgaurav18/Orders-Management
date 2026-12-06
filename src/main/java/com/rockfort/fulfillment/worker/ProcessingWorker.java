package com.rockfort.fulfillment.worker;

import com.rabbitmq.client.Channel;
import com.rockfort.fulfillment.messaging.EventEnvelope;
import com.rockfort.fulfillment.messaging.IdempotencyGuard;
import com.rockfort.fulfillment.messaging.JobRunner;
import com.rockfort.fulfillment.messaging.JobTransaction;
import com.rockfort.fulfillment.messaging.MessagingTopology;
import com.rockfort.fulfillment.order.Order;
import com.rockfort.fulfillment.order.OrderEvents;
import com.rockfort.fulfillment.order.OrderLifecycle;
import com.rockfort.fulfillment.order.OrderRepository;
import com.rockfort.fulfillment.order.OrderStatus;
import com.rockfort.fulfillment.outbox.EventTypes;
import com.rockfort.fulfillment.outbox.OutboxService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * PaymentConfirmed -> PROCESSING (warehouse picks and packs). From here on the customer can no
 * longer cancel (state machine). Emits OrderProcessing, which triggers shipment creation.
 */
@Slf4j
@Component
@Profile("worker")
public class ProcessingWorker {

    static final String CONSUMER = "order-processing";
    private static final String ACTOR = "processing-worker";

    private final JobRunner runner;
    private final JobTransaction tx;
    private final IdempotencyGuard idempotency;
    private final OrderRepository orders;
    private final OrderLifecycle lifecycle;
    private final OutboxService outbox;

    public ProcessingWorker(JobRunner runner, JobTransaction tx, IdempotencyGuard idempotency, OrderRepository orders,
                            OrderLifecycle lifecycle, OutboxService outbox) {
        this.runner = runner;
        this.tx = tx;
        this.idempotency = idempotency;
        this.orders = orders;
        this.lifecycle = lifecycle;
        this.outbox = outbox;
    }

    @RabbitListener(queues = MessagingTopology.Q_ORDER_PROCESSING)
    public void onMessage(Message message, Channel channel) throws IOException {
        runner.run(message, channel, MessagingTopology.Q_ORDER_PROCESSING, this::handle);
    }

    void handle(EventEnvelope envelope) {
        tx.run(() -> {
            if (!idempotency.firstTime(CONSUMER, envelope.eventId())) {
                return;
            }
            Order order = orders.findById(envelope.aggregateId()).orElseThrow();
            if (order.getStatus() != OrderStatus.PAYMENT_CONFIRMED) {
                log.info("Order {} is {} – not starting processing", order.getId(), order.getStatus());
                return;
            }
            lifecycle.transition(order, OrderStatus.PROCESSING, "picking and packing", ACTOR);
            outbox.append("Order", order.getId(), EventTypes.ORDER_PROCESSING, 1, order.getOrganizationId(),
                    order.getCorrelationId(), new OrderEvents.OrderProcessingV1(order.getId()));
        });
    }
}
