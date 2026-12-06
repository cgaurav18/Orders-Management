package com.rockfort.fulfillment.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Event payloads (the "payload" part of the outbox row / RabbitMQ message).
 * Suffix V1 = schema version 1 of that event. Events carry what consumers need so they
 * do not have to call back into the API.
 */
public final class OrderEvents {

    private OrderEvents() {
    }

    public record OrderCreatedV1(UUID orderId, UUID organizationId, String channel, String externalOrderRef,
                                 String shippingRegion, BigDecimal totalAmount, String currency,
                                 List<Line> items) {

        public record Line(UUID productId, String sku, int quantity, BigDecimal unitPrice) {
        }

        static OrderCreatedV1 from(Order o) {
            return new OrderCreatedV1(o.getId(), o.getOrganizationId(), o.getChannel(), o.getExternalOrderRef(),
                    o.getShippingRegion(), o.getTotalAmount(), o.getCurrency(),
                    o.getItems().stream()
                            .map(i -> new Line(i.getProductId(), i.getSku(), i.getQuantity(), i.getUnitPrice()))
                            .toList());
        }
    }

    /** Stock is held; payment can be taken now. */
    public record InventoryReservedV1(UUID orderId, BigDecimal totalAmount, String currency, Instant expiresAt,
                                      List<Allocation> allocations) {

        public record Allocation(UUID warehouseId, UUID productId, int quantity) {
        }
    }

    /** Order reached FAILED (no stock, payment declined, ...). Triggers compensation. */
    public record OrderFailedV1(UUID orderId, OrderStatus previousStatus, String reason) {
    }

    /** Order was cancelled (by a user, or because the reservation expired). Triggers compensation. */
    public record OrderCancelledV1(UUID orderId, OrderStatus previousStatus, String reason) {
    }

    public record PaymentConfirmedV1(UUID orderId, UUID paymentId, String providerPaymentId, BigDecimal amount) {
    }

    public record PaymentRefundRequestedV1(UUID orderId, UUID paymentId, String reason) {
    }

    /** Payment done – the warehouse(s) can pick and pack. */
    public record OrderProcessingV1(UUID orderId) {
    }

    public record ShipmentCreatedV1(UUID orderId, UUID shipmentId, UUID warehouseId, String trackingNumber) {
    }

    public record OrderShippedV1(UUID orderId, List<String> trackingNumbers) {
    }

    public record OrderDeliveredV1(UUID orderId) {
    }
}
