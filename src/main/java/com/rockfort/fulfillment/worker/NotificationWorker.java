package com.rockfort.fulfillment.worker;

import com.rabbitmq.client.Channel;
import com.rockfort.fulfillment.messaging.EventEnvelope;
import com.rockfort.fulfillment.messaging.IdempotencyGuard;
import com.rockfort.fulfillment.messaging.JobRunner;
import com.rockfort.fulfillment.messaging.JobTransaction;
import com.rockfort.fulfillment.messaging.MessagingTopology;
import com.rockfort.fulfillment.order.OrderRepository;
import com.rockfort.fulfillment.outbox.EventTypes;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Map;

/**
 * Simulated customer notifications (e-mail/SMS are just logged). Subscribed to every event,
 * ignores the ones customers do not care about. Idempotent so nobody gets the same mail twice.
 */
@Slf4j
@Component
@Profile("worker")
public class NotificationWorker {

    static final String CONSUMER = "notification";

    private static final Map<String, String> TEMPLATES = Map.of(
            EventTypes.ORDER_CREATED, "We received your order",
            EventTypes.PAYMENT_CONFIRMED, "Payment received, we are preparing your order",
            EventTypes.ORDER_SHIPPED, "Your order is on its way",
            EventTypes.ORDER_DELIVERED, "Your order was delivered",
            EventTypes.ORDER_CANCELLED, "Your order was cancelled",
            EventTypes.ORDER_FAILED, "We could not fulfil your order");

    private final JobRunner runner;
    private final JobTransaction tx;
    private final IdempotencyGuard idempotency;
    private final OrderRepository orders;

    public NotificationWorker(JobRunner runner, JobTransaction tx, IdempotencyGuard idempotency,
                              OrderRepository orders) {
        this.runner = runner;
        this.tx = tx;
        this.idempotency = idempotency;
        this.orders = orders;
    }

    @RabbitListener(queues = MessagingTopology.Q_NOTIFICATION)
    public void onMessage(Message message, Channel channel) throws IOException {
        runner.run(message, channel, MessagingTopology.Q_NOTIFICATION, this::handle);
    }

    void handle(EventEnvelope envelope) {
        String text = TEMPLATES.get(envelope.eventType());
        if (text == null) {
            return; // internal event, no customer notification
        }
        tx.run(() -> {
            if (!idempotency.firstTime(CONSUMER, envelope.eventId())) {
                return;
            }
            orders.findById(envelope.aggregateId()).ifPresent(order ->
                    log.info("NOTIFY email to {} – order {}: \"{}\"",
                            order.getCustomerEmail(), order.getExternalOrderRef(), text));
        });
    }
}
