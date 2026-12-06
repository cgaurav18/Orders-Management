package com.rockfort.fulfillment.order;

import java.math.BigDecimal;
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
}
