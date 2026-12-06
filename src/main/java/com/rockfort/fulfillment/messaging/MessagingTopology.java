package com.rockfort.fulfillment.messaging;

import com.rockfort.fulfillment.outbox.EventTypes;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * RabbitMQ topology – declared automatically on startup by every instance (idempotent).
 *
 * <pre>
 * fulfillment.events (topic exchange, routing key = event type)
 *   OrderCreated                 -> fulfillment.inventory-reservation
 *   InventoryReserved            -> fulfillment.payment
 *   PaymentConfirmed             -> fulfillment.order-processing
 *   OrderProcessing              -> fulfillment.shipment
 *   OrderCancelled / OrderFailed /
 *   PaymentRefundRequested       -> fulfillment.compensation   (undo reservations, refund)
 *   # (every event)              -> fulfillment.notification
 *
 * For every work queue Q:
 *   Q.retry.1..N  delay queues: no consumers, messages wait for the TTL then are
 *                 dead-lettered back into Q (exponential backoff, state kept in the broker)
 *   Q.dlq         dead-letter queue for jobs that exhausted their retries (replayable, step 9)
 * </pre>
 * All queues are durable and messages persistent, so a broker restart loses nothing.
 */
@Configuration
public class MessagingTopology {

    public static final String EVENTS_EXCHANGE = "fulfillment.events";

    public static final String Q_INVENTORY_RESERVATION = "fulfillment.inventory-reservation";
    public static final String Q_PAYMENT = "fulfillment.payment";
    public static final String Q_ORDER_PROCESSING = "fulfillment.order-processing";
    public static final String Q_SHIPMENT = "fulfillment.shipment";
    public static final String Q_COMPENSATION = "fulfillment.compensation";
    public static final String Q_NOTIFICATION = "fulfillment.notification";

    /** work queue -> event types (routing keys) it receives */
    static final Map<String, List<String>> BINDINGS = Map.of(
            Q_INVENTORY_RESERVATION, List.of(EventTypes.ORDER_CREATED),
            Q_PAYMENT, List.of(EventTypes.INVENTORY_RESERVED),
            Q_ORDER_PROCESSING, List.of(EventTypes.PAYMENT_CONFIRMED),
            Q_SHIPMENT, List.of(EventTypes.ORDER_PROCESSING),
            Q_COMPENSATION, List.of(EventTypes.ORDER_CANCELLED, EventTypes.ORDER_FAILED,
                    EventTypes.PAYMENT_REFUND_REQUESTED),
            Q_NOTIFICATION, List.of("#"));

    public static String retryQueue(String queue, int tier) {
        return queue + ".retry." + tier;
    }

    public static String deadLetterQueue(String queue) {
        return queue + ".dlq";
    }

    public static List<String> workQueues() {
        return BINDINGS.keySet().stream().sorted().toList();
    }

    @Bean
    Declarables fulfillmentTopology(MessagingProperties retry) {
        List<Declarable> d = new ArrayList<>();
        TopicExchange events = new TopicExchange(EVENTS_EXCHANGE, true, false);
        d.add(events);

        BINDINGS.forEach((queueName, routingKeys) -> {
            // work queue: if a message is ever rejected without our retry logic (e.g. a crash
            // in the error handler itself), RabbitMQ moves it to the DLQ instead of dropping it
            Queue work = QueueBuilder.durable(queueName)
                    .deadLetterExchange("")
                    .deadLetterRoutingKey(deadLetterQueue(queueName))
                    .build();
            d.add(work);
            routingKeys.forEach(rk -> d.add(BindingBuilder.bind(work).to(events).with(rk)));

            // retry tiers: the default exchange ("") routes by queue name, so publishing to
            // "Q.retry.2" puts the message there; after the TTL it is dead-lettered back to Q
            for (int tier = 1; tier <= retry.retryTiers(); tier++) {
                d.add(QueueBuilder.durable(retryQueue(queueName, tier))
                        .ttl((int) retry.delayForTier(tier).toMillis())
                        .deadLetterExchange("")
                        .deadLetterRoutingKey(queueName)
                        .build());
            }
            d.add(QueueBuilder.durable(deadLetterQueue(queueName)).build());
        });
        return new Declarables(d);
    }
}
