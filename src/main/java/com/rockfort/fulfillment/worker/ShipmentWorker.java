package com.rockfort.fulfillment.worker;

import com.rabbitmq.client.Channel;
import com.rockfort.fulfillment.integration.ProviderUnavailableException;
import com.rockfort.fulfillment.integration.ShipmentRejectedException;
import com.rockfort.fulfillment.integration.ShippingGateway;
import com.rockfort.fulfillment.integration.ShippingGateway.ShipmentRequest;
import com.rockfort.fulfillment.inventory.InventoryService;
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
import com.rockfort.fulfillment.order.Reservation;
import com.rockfort.fulfillment.order.ReservationRepository;
import com.rockfort.fulfillment.outbox.EventTypes;
import com.rockfort.fulfillment.outbox.OutboxService;
import com.rockfort.fulfillment.shipping.Shipment;
import com.rockfort.fulfillment.shipping.ShipmentRepository;
import com.rockfort.fulfillment.shipping.ShipmentService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * OrderProcessing -> one shipment per warehouse -> SHIPPED.
 * <pre>
 *  tx 1        create a PENDING shipment row per warehouse (UNIQUE(order, warehouse))
 *  per parcel  call the courier (outside tx), then save its tracking number (own short tx)
 *              -> progress survives a crash/retry; finished parcels are not booked again
 *  tx 2        reservations RESERVED->SHIPPED, stock leaves the warehouse, order -> SHIPPED,
 *              ShipmentCreated per parcel + OrderShipped
 * </pre>
 * Courier refuses permanently -> order FAILED -> compensation releases stock and refunds.
 */
@Slf4j
@Component
@Profile("worker")
public class ShipmentWorker {

    static final String CONSUMER = "shipment";
    private static final String ACTOR = "shipment-worker";

    private record Parcel(UUID shipmentId, UUID warehouseId, String address, String region, String email, int units) {
    }

    private final JobRunner runner;
    private final JobTransaction tx;
    private final IdempotencyGuard idempotency;
    private final OrderRepository orders;
    private final ReservationRepository reservations;
    private final ShipmentRepository shipments;
    private final ShipmentService shipmentService;
    private final InventoryService inventory;
    private final OrderLifecycle lifecycle;
    private final OutboxService outbox;
    private final ShippingGateway gateway;

    public ShipmentWorker(JobRunner runner, JobTransaction tx, IdempotencyGuard idempotency, OrderRepository orders,
                          ReservationRepository reservations, ShipmentRepository shipments,
                          ShipmentService shipmentService, InventoryService inventory, OrderLifecycle lifecycle,
                          OutboxService outbox, ShippingGateway gateway) {
        this.runner = runner;
        this.tx = tx;
        this.idempotency = idempotency;
        this.orders = orders;
        this.reservations = reservations;
        this.shipments = shipments;
        this.shipmentService = shipmentService;
        this.inventory = inventory;
        this.lifecycle = lifecycle;
        this.outbox = outbox;
        this.gateway = gateway;
    }

    @RabbitListener(queues = MessagingTopology.Q_SHIPMENT)
    public void onMessage(Message message, Channel channel) throws IOException {
        runner.run(message, channel, MessagingTopology.Q_SHIPMENT, this::handle);
    }

    void handle(EventEnvelope envelope) {
        UUID orderId = runner.payload(envelope, OrderEvents.OrderProcessingV1.class, 1).orderId();
        if (idempotency.alreadyProcessed(CONSUMER, envelope.eventId())) {
            return;
        }

        // tx 1: one shipment row per warehouse that holds stock for this order
        List<Parcel> parcels = tx.execute(() -> {
            Order order = orders.findById(orderId).orElseThrow();
            if (order.getStatus() != OrderStatus.PROCESSING) {
                return List.<Parcel>of();
            }
            Map<UUID, Integer> unitsByWarehouse = reservations.findByOrderIdAndStatus(orderId, Reservation.Status.RESERVED)
                    .stream().collect(Collectors.groupingBy(Reservation::getWarehouseId,
                            Collectors.summingInt(Reservation::getQuantity)));
            List<Parcel> todo = new ArrayList<>();
            unitsByWarehouse.forEach((warehouseId, units) -> {
                Shipment s = shipments.findByOrderIdAndWarehouseId(orderId, warehouseId).orElseGet(() -> {
                    Shipment ns = new Shipment();
                    ns.setOrderId(orderId);
                    ns.setWarehouseId(warehouseId);
                    ns.setProvider(gateway.name());
                    return shipments.save(ns);
                });
                if (s.getStatus() == Shipment.Status.PENDING) {
                    todo.add(new Parcel(s.getId(), warehouseId, order.getShippingAddress(), order.getShippingRegion(),
                            order.getCustomerEmail(), units));
                }
            });
            return todo;
        });

        // book each parcel with the courier
        for (Parcel parcel : parcels) {
            try {
                var result = gateway.createShipment(new ShipmentRequest(parcel.shipmentId(), parcel.address(),
                        parcel.region(), parcel.email(), parcel.units()));
                tx.run(() -> shipments.findById(parcel.shipmentId()).ifPresent(s -> {
                    s.setProviderShipmentId(result.providerShipmentId());
                    s.setTrackingNumber(result.trackingNumber());
                    s.setStatus(Shipment.Status.CREATED);
                    s.setAttempts(s.getAttempts() + 1);
                }));
            } catch (ProviderUnavailableException e) {
                tx.run(() -> shipments.findById(parcel.shipmentId()).ifPresent(s -> {
                    s.setAttempts(s.getAttempts() + 1);
                    s.setLastError(e.getMessage());
                }));
                throw e; // retry the whole job later; parcels already booked are skipped
            } catch (ShipmentRejectedException e) {
                failOrder(orderId, parcel.shipmentId(), e.getMessage(), envelope);
                return;
            }
        }

        // tx 2: goods leave the warehouse
        tx.run(() -> {
            Order order = orders.findById(orderId).orElseThrow();
            if (order.getStatus() != OrderStatus.PROCESSING) {
                idempotency.firstTime(CONSUMER, envelope.eventId());
                return;
            }
            for (Reservation r : reservations.findByOrderIdAndStatus(orderId, Reservation.Status.RESERVED)) {
                if (reservations.changeStatus(r.getId(), Reservation.Status.RESERVED, Reservation.Status.SHIPPED,
                        Instant.now()) == 1) {
                    inventory.ship(r.getWarehouseId(), r.getProductId(), r.getQuantity(), orderId, ACTOR);
                }
            }
            List<Shipment> all = shipments.findByOrderId(orderId);
            lifecycle.transition(order, OrderStatus.SHIPPED, all.size() + " parcel(s) handed to " + gateway.name(), ACTOR);
            for (Shipment s : all) {
                outbox.append("Order", orderId, EventTypes.SHIPMENT_CREATED, 1, order.getOrganizationId(),
                        order.getCorrelationId(), new OrderEvents.ShipmentCreatedV1(orderId, s.getId(),
                                s.getWarehouseId(), s.getTrackingNumber()));
            }
            outbox.append("Order", orderId, EventTypes.ORDER_SHIPPED, 1, order.getOrganizationId(),
                    order.getCorrelationId(), new OrderEvents.OrderShippedV1(orderId,
                            all.stream().map(Shipment::getTrackingNumber).toList()));
            // a very fast courier may already have delivered before we got here
            shipmentService.completeOrderIfAllDelivered(orderId, ACTOR);
            idempotency.firstTime(CONSUMER, envelope.eventId());
        });
    }

    private void failOrder(UUID orderId, UUID shipmentId, String reason, EventEnvelope envelope) {
        tx.run(() -> {
            shipments.findById(shipmentId).ifPresent(s -> {
                s.setStatus(Shipment.Status.FAILED);
                s.setLastError(reason);
            });
            Order order = orders.findById(orderId).orElseThrow();
            if (order.getStatus() == OrderStatus.PROCESSING) {
                OrderStatus previous = order.getStatus();
                lifecycle.transition(order, OrderStatus.FAILED, reason, ACTOR);
                outbox.append("Order", orderId, EventTypes.ORDER_FAILED, 1, order.getOrganizationId(),
                        order.getCorrelationId(), new OrderEvents.OrderFailedV1(orderId, previous, reason));
            }
            idempotency.firstTime(CONSUMER, envelope.eventId());
        });
        log.warn("Order {} failed: courier rejected shipment: {}", orderId, reason);
    }
}
