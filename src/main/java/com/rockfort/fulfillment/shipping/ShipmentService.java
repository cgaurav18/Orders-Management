package com.rockfort.fulfillment.shipping;

import com.rockfort.fulfillment.integration.ShippingGateway;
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
 * Applies courier status updates (webhook or poller). Statuses only move FORWARD
 * (CREATED < IN_TRANSIT < DELIVERED): if "delivered" arrives before "in transit", the late
 * "in transit" is recognised as stale and ignored. When every parcel of an order is delivered,
 * the order becomes DELIVERED.
 */
@Slf4j
@Service
public class ShipmentService {

    private final ShipmentRepository shipments;
    private final OrderRepository orders;
    private final OrderLifecycle lifecycle;
    private final OutboxService outbox;

    public ShipmentService(ShipmentRepository shipments, OrderRepository orders, OrderLifecycle lifecycle,
                           OutboxService outbox) {
        this.shipments = shipments;
        this.orders = orders;
        this.lifecycle = lifecycle;
        this.outbox = outbox;
    }

    /** @return true if applied, false if stale / duplicate / unknown */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean applyStatus(UUID shipmentId, ShippingGateway.Status providerStatus, Instant occurredAt, String actor) {
        Shipment s = shipments.lockById(shipmentId).orElse(null);
        if (s == null) {
            log.warn("Shipment {} not found – ignoring {} from {}", shipmentId, providerStatus, actor);
            return false;
        }
        Shipment.Status target = Shipment.Status.valueOf(providerStatus.name());
        if (s.getStatus().isFinal() || target.ordinal() <= s.getStatus().ordinal()) {
            log.info("Shipment {} is {} – ignoring stale/duplicate {} from {}", shipmentId, s.getStatus(), target, actor);
            return false;
        }
        if (occurredAt != null && s.getLastEventAt() != null && occurredAt.isBefore(s.getLastEventAt())) {
            log.info("Shipment {}: event from {} older than last applied – ignored", shipmentId, occurredAt);
            return false;
        }
        s.setStatus(target);
        if (occurredAt != null) s.setLastEventAt(occurredAt);
        log.info("Shipment {} -> {} ({})", shipmentId, target, actor);
        if (target == Shipment.Status.DELIVERED) {
            completeOrderIfAllDelivered(s.getOrderId(), actor);
        }
        return true;
    }

    /** SHIPPED -> DELIVERED once every parcel of the order has arrived. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void completeOrderIfAllDelivered(UUID orderId, String actor) {
        Order order = orders.findById(orderId).orElseThrow();
        if (order.getStatus() != OrderStatus.SHIPPED) {
            return; // the shipment worker re-checks after it moves the order to SHIPPED
        }
        boolean allDelivered = shipments.findByOrderId(orderId).stream()
                .allMatch(x -> x.getStatus() == Shipment.Status.DELIVERED);
        if (allDelivered) {
            lifecycle.transition(order, OrderStatus.DELIVERED, "all parcels delivered", actor);
            outbox.append("Order", orderId, EventTypes.ORDER_DELIVERED, 1, order.getOrganizationId(),
                    order.getCorrelationId(), new OrderEvents.OrderDeliveredV1(orderId));
        }
    }
}
