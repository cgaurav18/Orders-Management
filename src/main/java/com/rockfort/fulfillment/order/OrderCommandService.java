package com.rockfort.fulfillment.order;

import com.rockfort.fulfillment.common.ApiException;
import com.rockfort.fulfillment.order.OrderDtos.OrderResponse;
import com.rockfort.fulfillment.order.OrderDtos.StatusHistoryResponse;
import com.rockfort.fulfillment.outbox.EventTypes;
import com.rockfort.fulfillment.outbox.OutboxService;
import com.rockfort.fulfillment.payment.PaymentRepository;
import com.rockfort.fulfillment.shipping.ShipmentRepository;
import com.rockfort.fulfillment.security.AuthPrincipal;
import com.rockfort.fulfillment.security.CurrentUser;
import com.rockfort.fulfillment.security.Role;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/** Reading orders and user-initiated commands (cancel). */
@Slf4j
@Service
public class OrderCommandService {

    private final OrderRepository orders;
    private final OrderStatusHistoryRepository history;
    private final ReservationRepository reservations;
    private final OrderLifecycle lifecycle;
    private final OutboxService outbox;
    private final PaymentRepository payments;
    private final ShipmentRepository shipments;

    public OrderCommandService(OrderRepository orders, OrderStatusHistoryRepository history,
                               ReservationRepository reservations, OrderLifecycle lifecycle, OutboxService outbox,
                               PaymentRepository payments, ShipmentRepository shipments) {
        this.orders = orders;
        this.history = history;
        this.reservations = reservations;
        this.lifecycle = lifecycle;
        this.outbox = outbox;
        this.payments = payments;
        this.shipments = shipments;
    }

    @Transactional(readOnly = true)
    public OrderResponse get(UUID id) {
        return toResponse(loadAccessible(id));
    }

    /**
     * Cancelling only changes the order state and emits OrderCancelled. Undoing the side effects
     * (releasing stock, refunding payment) is the job of the compensation worker – the same code
     * path that handles failed orders and expired reservations.
     * The state machine rejects cancelling once the goods are being picked (PROCESSING) or later.
     */
    @Transactional
    public OrderResponse cancel(UUID id, String reason) {
        Order order = loadAccessible(id);
        OrderStatus previous = order.getStatus();
        String actor = CurrentUser.get().name();
        lifecycle.transition(order, OrderStatus.CANCELLED, "cancelled: " + reason, actor);
        outbox.append("Order", order.getId(), EventTypes.ORDER_CANCELLED, 1, order.getOrganizationId(),
                order.getCorrelationId(), new OrderEvents.OrderCancelledV1(order.getId(), previous, reason));
        log.info("Order {} cancelled by {} (was {})", id, actor, previous);
        return toResponse(order);
    }

    private Order loadAccessible(UUID id) {
        AuthPrincipal p = CurrentUser.get();
        return orders.findById(id)
                .filter(o -> CurrentUser.canAccessOrg(o.getOrganizationId()))
                .filter(o -> p.role() != Role.API_CLIENT || p.id().equals(o.getApiClientId()))
                .orElseThrow(() -> ApiException.notFound("Order"));
    }

    private OrderResponse toResponse(Order order) {
        var hist = history.findByOrderIdOrderByCreatedAt(order.getId()).stream().map(StatusHistoryResponse::from).toList();
        var payment = payments.findByOrderId(order.getId()).map(OrderDtos.PaymentView::from).orElse(null);
        return OrderResponse.from(order, reservations.describe(order.getId()), payment,
                shipments.describe(order.getId()), hist);
    }
}
