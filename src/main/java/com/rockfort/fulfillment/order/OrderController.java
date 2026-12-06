package com.rockfort.fulfillment.order;

import com.rockfort.fulfillment.common.ApiException;
import com.rockfort.fulfillment.common.PageResponse;
import com.rockfort.fulfillment.order.OrderDtos.CreateOrderRequest;
import com.rockfort.fulfillment.order.OrderDtos.OrderResponse;
import com.rockfort.fulfillment.order.OrderDtos.OrderSummary;
import com.rockfort.fulfillment.order.OrderDtos.StatusHistoryResponse;
import com.rockfort.fulfillment.security.AuthPrincipal;
import com.rockfort.fulfillment.security.CurrentUser;
import com.rockfort.fulfillment.security.Role;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.UUID;

@Tag(name = "Orders")
@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

    private final OrderIngestionService ingestion;
    private final OrderRepository orders;
    private final OrderStatusHistoryRepository history;

    public OrderController(OrderIngestionService ingestion, OrderRepository orders,
                           OrderStatusHistoryRepository history) {
        this.ingestion = ingestion;
        this.orders = orders;
        this.history = history;
    }

    @Operation(summary = "Submit an order (idempotent)",
            description = """
                    Send a unique Idempotency-Key per logical order. Retrying with the same key and body returns \
                    the original order (200, header Idempotent-Replayed: true) instead of creating a duplicate. \
                    Same key with a different body -> 422. Same channel order number with a new key -> 409.""")
    @PostMapping
    @PreAuthorize("hasAnyRole('API_CLIENT','ORG_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<OrderResponse> create(
            @Parameter(description = "Unique per logical order, e.g. the channel's order number + attempt id")
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest req) {
        var result = ingestion.ingest(req, idempotencyKey);
        if (result.replayed()) {
            return ResponseEntity.ok().header("Idempotent-Replayed", "true").body(result.order());
        }
        return ResponseEntity.status(HttpStatus.CREATED)
                .location(URI.create("/api/v1/orders/" + result.order().id()))
                .body(result.order());
    }

    @Operation(summary = "List orders (API clients see only the orders they submitted)")
    @GetMapping
    @PreAuthorize("hasAnyRole('API_CLIENT','ORG_ADMIN','SUPER_ADMIN')")
    @Transactional(readOnly = true)
    public PageResponse<OrderSummary> list(@RequestParam(required = false) UUID organizationId,
                                           @RequestParam(required = false) OrderStatus status,
                                           @RequestParam(required = false) String channel,
                                           @RequestParam(defaultValue = "0") int page,
                                           @RequestParam(defaultValue = "20") int size) {
        AuthPrincipal p = CurrentUser.get();
        UUID orgId = CurrentUser.resolveOrg(organizationId);
        UUID apiClientId = p.role() == Role.API_CLIENT ? p.id() : null;
        var pageable = PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, 100), Sort.by("createdAt").descending());
        return PageResponse.of(orders.search(orgId, status, channel, apiClientId, pageable), OrderSummary::from);
    }

    @Operation(summary = "Order details with items and full status history")
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('API_CLIENT','ORG_ADMIN','SUPER_ADMIN')")
    @Transactional(readOnly = true)
    public OrderResponse get(@PathVariable UUID id) {
        AuthPrincipal p = CurrentUser.get();
        Order order = orders.findById(id)
                .filter(o -> CurrentUser.canAccessOrg(o.getOrganizationId()))
                .filter(o -> p.role() != Role.API_CLIENT || p.id().equals(o.getApiClientId()))
                .orElseThrow(() -> ApiException.notFound("Order"));
        var hist = history.findByOrderIdOrderByCreatedAt(id).stream().map(StatusHistoryResponse::from).toList();
        return OrderResponse.from(order, hist);
    }
}
