package com.rockfort.fulfillment.worker;

import com.rabbitmq.client.Channel;
import com.rockfort.fulfillment.allocation.AllocationEngine;
import com.rockfort.fulfillment.allocation.AllocationService;
import com.rockfort.fulfillment.chaos.ChaosService;
import com.rockfort.fulfillment.chaos.CrashPoint;
import com.rockfort.fulfillment.identity.Organization;
import com.rockfort.fulfillment.identity.OrganizationRepository;
import com.rockfort.fulfillment.inventory.InventoryService;
import com.rockfort.fulfillment.messaging.EventEnvelope;
import com.rockfort.fulfillment.messaging.IdempotencyGuard;
import com.rockfort.fulfillment.messaging.JobRunner;
import com.rockfort.fulfillment.messaging.JobTransaction;
import com.rockfort.fulfillment.messaging.MessagingTopology;
import com.rockfort.fulfillment.messaging.NonRetryableException;
import com.rockfort.fulfillment.order.Order;
import com.rockfort.fulfillment.order.OrderEvents;
import com.rockfort.fulfillment.order.OrderEvents.InventoryReservedV1;
import com.rockfort.fulfillment.order.OrderLifecycle;
import com.rockfort.fulfillment.order.OrderRepository;
import com.rockfort.fulfillment.order.OrderStatus;
import com.rockfort.fulfillment.order.Reservation;
import com.rockfort.fulfillment.order.ReservationRepository;
import com.rockfort.fulfillment.outbox.EventTypes;
import com.rockfort.fulfillment.outbox.OutboxService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;

/**
 * OrderCreated -> allocate warehouses -> reserve stock -> INVENTORY_RESERVED.
 * <p>
 * Everything happens in ONE transaction, and the message is acked only after commit:
 * <pre>
 *  1. idempotency marker (processed_messages)   duplicate delivery?  -> skip
 *  2. state guard                                order not PENDING?   -> skip
 *  3. allocation plan                            no stock?            -> FAILED + OrderFailed
 *  4. atomic reserve per allocation + reservation rows
 *  5. order -> INVENTORY_RESERVED + InventoryReserved event (outbox)
 * </pre>
 * CRASH SCENARIO: a crash before commit rolls everything back (Postgres aborts the open
 * transaction when the connection dies) and RabbitMQ redelivers the unacked message; a crash
 * after commit leaves the marker, so the redelivery is skipped. Stock is reserved exactly once.
 */
@Slf4j
@Component
@Profile("worker")
public class ReservationWorker {

    static final String CONSUMER = "inventory-reservation";
    private static final String ACTOR = "reservation-worker";

    private final JobRunner runner;
    private final JobTransaction tx;
    private final IdempotencyGuard idempotency;
    private final OrderRepository orders;
    private final OrganizationRepository organizations;
    private final AllocationService allocation;
    private final InventoryService inventory;
    private final ReservationRepository reservations;
    private final OrderLifecycle lifecycle;
    private final OutboxService outbox;
    private final ChaosService chaos;

    public ReservationWorker(JobRunner runner, JobTransaction tx, IdempotencyGuard idempotency,
                             OrderRepository orders, OrganizationRepository organizations,
                             AllocationService allocation, InventoryService inventory,
                             ReservationRepository reservations, OrderLifecycle lifecycle,
                             OutboxService outbox, ChaosService chaos) {
        this.runner = runner;
        this.tx = tx;
        this.idempotency = idempotency;
        this.orders = orders;
        this.organizations = organizations;
        this.allocation = allocation;
        this.inventory = inventory;
        this.reservations = reservations;
        this.lifecycle = lifecycle;
        this.outbox = outbox;
        this.chaos = chaos;
    }

    @RabbitListener(queues = MessagingTopology.Q_INVENTORY_RESERVATION)
    public void onMessage(Message message, Channel channel) throws IOException {
        runner.run(message, channel, MessagingTopology.Q_INVENTORY_RESERVATION, this::handle);
    }

    void handle(EventEnvelope envelope) {
        var event = runner.payload(envelope, OrderEvents.OrderCreatedV1.class, 1);
        tx.run(() -> {
            if (!idempotency.firstTime(CONSUMER, envelope.eventId())) {
                log.info("Duplicate delivery of {} – already processed, skipping", envelope.eventId());
                return;
            }
            Order order = orders.findById(event.orderId())
                    .orElseThrow(() -> new NonRetryableException("Order " + event.orderId() + " not found"));
            if (order.getStatus() != OrderStatus.PENDING) {
                log.info("Order {} is {} – nothing to reserve", order.getId(), order.getStatus());
                return;
            }
            Organization org = organizations.findById(order.getOrganizationId()).orElseThrow();

            AllocationEngine.Plan plan = allocation.plan(order, org);
            if (!plan.success()) {
                fail(order, plan.failureReason());
                return;
            }

            Instant expiresAt = Instant.now().plus(Duration.ofMinutes(org.getReservationTtlMinutes()));
            for (AllocationEngine.Allocation a : plan.allocations()) {
                boolean ok = inventory.reserve(a.warehouseId(), a.productId(), a.quantity(), order.getId(), ACTOR);
                if (!ok) {
                    // someone took the stock after we planned: roll back everything and retry with fresh numbers
                    throw new StockChangedException("Stock changed during allocation of order " + order.getId());
                }
                Reservation r = new Reservation();
                r.setOrderId(order.getId());
                r.setWarehouseId(a.warehouseId());
                r.setProductId(a.productId());
                r.setQuantity(a.quantity());
                r.setExpiresAt(expiresAt);
                reservations.save(r);
            }

            chaos.maybeCrash(CrashPoint.AFTER_RESERVE_BEFORE_COMMIT, MessagingTopology.Q_INVENTORY_RESERVATION);

            lifecycle.transition(order, OrderStatus.INVENTORY_RESERVED,
                    "reserved in " + plan.warehouseCount() + " warehouse(s)", ACTOR);
            outbox.append("Order", order.getId(), EventTypes.INVENTORY_RESERVED, 1, order.getOrganizationId(),
                    order.getCorrelationId(), new InventoryReservedV1(order.getId(), order.getTotalAmount(),
                            order.getCurrency(), expiresAt,
                            plan.allocations().stream()
                                    .map(a -> new InventoryReservedV1.Allocation(a.warehouseId(), a.productId(), a.quantity()))
                                    .toList()));
            log.info("Order {} reserved in {} warehouse(s), expires {}", order.getId(), plan.warehouseCount(), expiresAt);
        });
    }

    private void fail(Order order, String reason) {
        OrderStatus previous = order.getStatus();
        lifecycle.transition(order, OrderStatus.FAILED, reason, ACTOR);
        outbox.append("Order", order.getId(), EventTypes.ORDER_FAILED, 1, order.getOrganizationId(),
                order.getCorrelationId(), new OrderEvents.OrderFailedV1(order.getId(), previous, reason));
        log.warn("Order {} failed allocation: {}", order.getId(), reason);
    }

    /** Temporary condition -> normal retry with backoff. */
    static class StockChangedException extends RuntimeException {
        StockChangedException(String message) {
            super(message);
        }
    }
}
