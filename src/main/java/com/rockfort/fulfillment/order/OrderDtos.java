package com.rockfort.fulfillment.order;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class OrderDtos {

    private OrderDtos() {
    }

    /**
     * Incoming order from a sales channel. Note: there is NO price field – prices come from
     * our catalogue, a client can never decide what it pays.
     */
    public record CreateOrderRequest(
            @NotBlank @Size(max = 100) @Pattern(regexp = "^[A-Za-z0-9._:/-]+$") String externalOrderRef,
            @NotNull @Valid Customer customer,
            @NotBlank @Size(max = 500) String shippingAddress,
            @NotBlank @Pattern(regexp = "^[A-Za-z0-9-]{2,10}$", message = "region code, e.g. MH") String shippingRegion,
            @Pattern(regexp = "^[A-Z]{3}$", message = "ISO 4217, e.g. INR") String currency,
            @NotEmpty @Size(max = 50) List<@Valid @NotNull Item> items,
            /* only for ORG_ADMIN / SUPER_ADMIN entering an order manually; API clients use their own channel */
            @Pattern(regexp = "^[A-Z][A-Z0-9_]{1,49}$") String channel,
            UUID organizationId) {

        public record Customer(@NotBlank @Size(max = 200) String name,
                               @NotBlank @Email @Size(max = 255) String email) {
        }

        public record Item(@NotBlank @Size(max = 64) String sku,
                           @NotNull @Min(1) @Max(1000) Integer quantity) {
        }
    }

    public record OrderItemResponse(UUID productId, String sku, int quantity, BigDecimal unitPrice, BigDecimal lineTotal) {
        static OrderItemResponse from(OrderItem i) {
            return new OrderItemResponse(i.getProductId(), i.getSku(), i.getQuantity(), i.getUnitPrice(),
                    i.getUnitPrice().multiply(BigDecimal.valueOf(i.getQuantity())));
        }
    }

    public record StatusHistoryResponse(OrderStatus from, OrderStatus to, String reason, String actor, Instant at) {
        static StatusHistoryResponse from(OrderStatusHistory h) {
            return new StatusHistoryResponse(h.getFromStatus(), h.getToStatus(), h.getReason(), h.getActor(), h.getCreatedAt());
        }
    }

    /** Where the allocation engine placed the stock (several warehouses = split order). */
    public record ReservationResponse(UUID warehouseId, String warehouseCode, String sku, int quantity,
                                      Reservation.Status status, Instant expiresAt) {
    }

    public record PaymentView(UUID id, com.rockfort.fulfillment.payment.Payment.Status status, String provider,
                              String providerPaymentId, BigDecimal amount, int attempts, String lastError) {
        public static PaymentView from(com.rockfort.fulfillment.payment.Payment p) {
            return new PaymentView(p.getId(), p.getStatus(), p.getProvider(), p.getProviderPaymentId(), p.getAmount(),
                    p.getAttempts(), p.getLastError());
        }
    }

    public record ShipmentView(UUID id, String warehouseCode, com.rockfort.fulfillment.shipping.Shipment.Status status,
                               String provider, String providerShipmentId, String trackingNumber, String lastError) {
    }

    public record CancelRequest(@NotBlank @Size(max = 300) String reason) {
    }

    public record OrderResponse(UUID id, UUID organizationId, String channel, String externalOrderRef,
                                OrderStatus status, String customerName, String customerEmail,
                                String shippingAddress, String shippingRegion, BigDecimal totalAmount,
                                String currency, UUID correlationId, String failureReason,
                                List<OrderItemResponse> items, List<ReservationResponse> reservations,
                                PaymentView payment, List<ShipmentView> shipments,
                                List<StatusHistoryResponse> history, Instant createdAt, Instant updatedAt) {

        static OrderResponse from(Order o, List<ReservationResponse> reservations, PaymentView payment,
                                  List<ShipmentView> shipments, List<StatusHistoryResponse> history) {
            return new OrderResponse(o.getId(), o.getOrganizationId(), o.getChannel(), o.getExternalOrderRef(),
                    o.getStatus(), o.getCustomerName(), o.getCustomerEmail(), o.getShippingAddress(),
                    o.getShippingRegion(), o.getTotalAmount(), o.getCurrency(), o.getCorrelationId(),
                    o.getFailureReason(), o.getItems().stream().map(OrderItemResponse::from).toList(),
                    reservations, payment, shipments, history, o.getCreatedAt(), o.getUpdatedAt());
        }
    }

    /** Light version for lists. */
    public record OrderSummary(UUID id, String channel, String externalOrderRef, OrderStatus status,
                               String shippingRegion, BigDecimal totalAmount, String currency, Instant createdAt) {
        static OrderSummary from(Order o) {
            return new OrderSummary(o.getId(), o.getChannel(), o.getExternalOrderRef(), o.getStatus(),
                    o.getShippingRegion(), o.getTotalAmount(), o.getCurrency(), o.getCreatedAt());
        }
    }
}
