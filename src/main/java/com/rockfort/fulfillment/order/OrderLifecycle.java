package com.rockfort.fulfillment.order;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The single gate for order status changes: validates the transition against the state
 * machine and writes the audit row – inside the caller's transaction.
 */
@Component
public class OrderLifecycle {

    private final OrderStatusHistoryRepository history;

    public OrderLifecycle(OrderStatusHistoryRepository history) {
        this.history = history;
    }

    /** Audit row for a brand-new order (which is born PENDING). Call after the order is persisted. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordCreated(Order order, String actor) {
        writeHistory(order, null, OrderStatus.PENDING, "order received", actor);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void transition(Order order, OrderStatus target, String reason, String actor) {
        OrderStatus from = order.getStatus();
        if (!from.canTransitionTo(target)) {
            throw new InvalidTransitionException(from, target);
        }
        order.setStatus(target);
        if (target == OrderStatus.FAILED || target == OrderStatus.CANCELLED) {
            order.setFailureReason(reason);
        }
        writeHistory(order, from, target, reason, actor);
    }

    private void writeHistory(Order order, OrderStatus from, OrderStatus to, String reason, String actor) {
        OrderStatusHistory h = new OrderStatusHistory();
        h.setOrderId(order.getId());
        h.setFromStatus(from);
        h.setToStatus(to);
        h.setReason(reason);
        h.setActor(actor);
        history.save(h);
    }
}
