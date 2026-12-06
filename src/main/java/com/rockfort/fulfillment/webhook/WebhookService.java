package com.rockfort.fulfillment.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.rockfort.fulfillment.integration.PaymentGateway;
import com.rockfort.fulfillment.integration.ShippingGateway;
import com.rockfort.fulfillment.payment.PaymentService;
import com.rockfort.fulfillment.shipping.ShipmentService;
import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * Processes a VERIFIED webhook in one transaction:
 * <ol>
 *   <li>record the provider's event id in webhook_events (UNIQUE) – a duplicate delivery inserts
 *       nothing and is acknowledged without doing anything</li>
 *   <li>apply it through the same service the workers use (stale events are ignored there)</li>
 * </ol>
 * If applying fails, the transaction (including the webhook_events row) rolls back and we answer
 * 5xx, so the provider retries later – nothing is lost and nothing is applied twice.
 */
@Slf4j
@Service
public class WebhookService {

    private final EntityManager em;
    private final PaymentService paymentService;
    private final ShipmentService shipmentService;

    public WebhookService(EntityManager em, PaymentService paymentService, ShipmentService shipmentService) {
        this.em = em;
        this.paymentService = paymentService;
        this.shipmentService = shipmentService;
    }

    @Transactional
    public String handlePayment(JsonNode event, String rawJson) {
        String eventId = event.path("id").asText();
        String type = event.path("type").asText();
        if (!recordOnce("SIMPAY", eventId, type, rawJson)) {
            log.info("Payment webhook {} ({}) is a duplicate – ignored", eventId, type);
            return "duplicate";
        }
        PaymentGateway.Outcome outcome = switch (type) {
            case "payment.succeeded" -> PaymentGateway.Outcome.SUCCEEDED;
            case "payment.failed" -> PaymentGateway.Outcome.DECLINED;
            default -> null;
        };
        if (outcome == null) {
            return "ignored_type";
        }
        JsonNode data = event.path("data");
        boolean applied = paymentService.applyOutcome(
                UUID.fromString(data.path("reference").asText()), outcome, data.path("paymentId").asText(null),
                Instant.parse(event.path("created").asText()), data.path("reason").asText(null), "webhook:SIMPAY");
        return applied ? "applied" : "stale_ignored";
    }

    @Transactional
    public String handleShipping(JsonNode event, String rawJson) {
        String eventId = event.path("id").asText();
        String type = event.path("type").asText();
        if (!recordOnce("SIMSHIP", eventId, type, rawJson)) {
            log.info("Shipping webhook {} ({}) is a duplicate – ignored", eventId, type);
            return "duplicate";
        }
        ShippingGateway.Status status = switch (type) {
            case "shipment.in_transit" -> ShippingGateway.Status.IN_TRANSIT;
            case "shipment.delivered" -> ShippingGateway.Status.DELIVERED;
            case "shipment.failed" -> ShippingGateway.Status.FAILED;
            default -> null;
        };
        if (status == null) {
            return "ignored_type";
        }
        boolean applied = shipmentService.applyStatus(UUID.fromString(event.path("data").path("reference").asText()),
                status, Instant.parse(event.path("created").asText()), "webhook:SIMSHIP");
        return applied ? "applied" : "stale_ignored";
    }

    /** @return true the first time this provider event id is seen */
    private boolean recordOnce(String provider, String eventId, String type, String rawJson) {
        return em.createNativeQuery("""
                        INSERT INTO webhook_events (provider, event_id, event_type, payload)
                        VALUES (:provider, :eventId, :type, CAST(:payload AS jsonb))
                        ON CONFLICT (provider, event_id) DO NOTHING
                        """)
                .setParameter("provider", provider)
                .setParameter("eventId", eventId)
                .setParameter("type", type)
                .setParameter("payload", rawJson)
                .executeUpdate() == 1;
    }
}
