package com.rockfort.fulfillment.outbox;

/**
 * Domain event names. Each event also carries an integer version: if a payload ever
 * changes incompatibly we publish "OrderCreated" v2 next to v1, and consumers pick the
 * version they understand – producers and consumers can be deployed independently.
 */
public final class EventTypes {

    private EventTypes() {
    }

    public static final String ORDER_CREATED = "OrderCreated";
    public static final String INVENTORY_RESERVED = "InventoryReserved";
    public static final String INVENTORY_RESERVATION_FAILED = "InventoryReservationFailed";
    public static final String PAYMENT_CONFIRMED = "PaymentConfirmed";
    public static final String PAYMENT_FAILED = "PaymentFailed";
    public static final String ORDER_PROCESSING = "OrderProcessing";
    public static final String SHIPMENT_CREATED = "ShipmentCreated";
    public static final String ORDER_SHIPPED = "OrderShipped";
    public static final String ORDER_DELIVERED = "OrderDelivered";
    public static final String ORDER_CANCELLED = "OrderCancelled";
    public static final String ORDER_FAILED = "OrderFailed";
    /** A payment succeeded for an order that was already cancelled/failed -> money must go back. */
    public static final String PAYMENT_REFUND_REQUESTED = "PaymentRefundRequested";
}
