package com.rockfort.fulfillment.order;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Order state machine. The happy path:
 * <pre>
 *   PENDING -> INVENTORY_RESERVED -> PAYMENT_CONFIRMED -> PROCESSING -> SHIPPED -> DELIVERED
 * </pre>
 * Stock is reserved BEFORE payment so we never take money for goods we cannot ship.
 * CANCELLED and FAILED are reachable until the goods are being picked (PROCESSING can only
 * fail, not be cancelled by the customer). DELIVERED / CANCELLED / FAILED are terminal.
 * <p>
 * Any transition not listed here is rejected – e.g. PENDING -> SHIPPED, or DELIVERED -> CANCELLED.
 */
public enum OrderStatus {
    PENDING, INVENTORY_RESERVED, PAYMENT_CONFIRMED, PROCESSING, SHIPPED, DELIVERED, CANCELLED, FAILED;

    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED = new EnumMap<>(OrderStatus.class);

    static {
        ALLOWED.put(PENDING, EnumSet.of(INVENTORY_RESERVED, CANCELLED, FAILED));
        ALLOWED.put(INVENTORY_RESERVED, EnumSet.of(PAYMENT_CONFIRMED, CANCELLED, FAILED));
        ALLOWED.put(PAYMENT_CONFIRMED, EnumSet.of(PROCESSING, CANCELLED, FAILED));
        ALLOWED.put(PROCESSING, EnumSet.of(SHIPPED, FAILED));
        ALLOWED.put(SHIPPED, EnumSet.of(DELIVERED));
        ALLOWED.put(DELIVERED, EnumSet.noneOf(OrderStatus.class));
        ALLOWED.put(CANCELLED, EnumSet.noneOf(OrderStatus.class));
        ALLOWED.put(FAILED, EnumSet.noneOf(OrderStatus.class));
    }

    public boolean canTransitionTo(OrderStatus target) {
        return ALLOWED.get(this).contains(target);
    }

    public boolean isTerminal() {
        return ALLOWED.get(this).isEmpty();
    }
}
