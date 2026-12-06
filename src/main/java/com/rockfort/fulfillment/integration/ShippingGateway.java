package com.rockfort.fulfillment.integration;

import java.time.Instant;
import java.util.UUID;

/**
 * Port to an external shipping/courier provider. Same rules as {@link PaymentGateway}:
 * {@code reference} (our shipment id) is the idempotency key, temporary failures throw
 * {@link ProviderUnavailableException}, a permanent refusal throws {@link ShipmentRejectedException}.
 */
public interface ShippingGateway {

    enum Status { CREATED, IN_TRANSIT, DELIVERED, FAILED }

    record ShipmentRequest(UUID reference, String address, String region, String customerEmail, int units) {
    }

    record ShipmentResult(String providerShipmentId, String trackingNumber) {
    }

    record StatusResult(Status status, Instant occurredAt) {
    }

    String name();

    ShipmentResult createShipment(ShipmentRequest request);

    StatusResult fetchStatus(String providerShipmentId);
}
