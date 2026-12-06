package com.rockfort.fulfillment.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rockfort.fulfillment.common.ApiException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * Public endpoints for provider callbacks. No JWT/API key: authenticity is proven by the HMAC
 * signature instead (see {@link WebhookSignature}). Always answers 2xx for events we have
 * accepted (even duplicates / stale ones) so the provider stops re-sending them.
 */
@Slf4j
@Tag(name = "Webhooks (provider callbacks)")
@RestController
@RequestMapping("/api/v1/webhooks")
public class WebhookController {

    private final WebhookService service;
    private final ObjectMapper objectMapper;
    private final String paymentSecret;
    private final String shippingSecret;
    private final Duration tolerance;

    public WebhookController(WebhookService service, ObjectMapper objectMapper,
                             @Value("${app.webhooks.payment-secret}") String paymentSecret,
                             @Value("${app.webhooks.shipping-secret}") String shippingSecret,
                             @Value("${app.webhooks.tolerance:5m}") Duration tolerance) {
        this.service = service;
        this.objectMapper = objectMapper;
        this.paymentSecret = paymentSecret;
        this.shippingSecret = shippingSecret;
        this.tolerance = tolerance;
    }

    @Operation(summary = "Payment provider callback (HMAC-signed)")
    @PostMapping("/payment")
    public Map<String, String> payment(@RequestHeader(value = WebhookSignature.H_TIMESTAMP, required = false) String ts,
                                       @RequestHeader(value = WebhookSignature.H_SIGNATURE, required = false) String sig,
                                       @RequestBody byte[] body) {
        verify(paymentSecret, ts, sig, body, "payment");
        return Map.of("status", service.handlePayment(parse(body), new String(body, StandardCharsets.UTF_8)));
    }

    @Operation(summary = "Shipping provider callback (HMAC-signed)")
    @PostMapping("/shipping")
    public Map<String, String> shipping(@RequestHeader(value = WebhookSignature.H_TIMESTAMP, required = false) String ts,
                                        @RequestHeader(value = WebhookSignature.H_SIGNATURE, required = false) String sig,
                                        @RequestBody byte[] body) {
        verify(shippingSecret, ts, sig, body, "shipping");
        return Map.of("status", service.handleShipping(parse(body), new String(body, StandardCharsets.UTF_8)));
    }

    private void verify(String secret, String ts, String sig, byte[] body, String provider) {
        if (!WebhookSignature.verify(secret, ts, sig, body, tolerance)) {
            log.warn("Rejected {} webhook with invalid or missing signature", provider);
            throw ApiException.unauthorized("Invalid webhook signature");
        }
    }

    private JsonNode parse(byte[] body) {
        try {
            JsonNode node = objectMapper.readTree(body);
            if (!node.hasNonNull("id") || !node.hasNonNull("type") || !node.hasNonNull("created")) {
                throw ApiException.badRequest("Webhook must contain id, type and created");
            }
            return node;
        } catch (IOException e) {
            throw ApiException.badRequest("Malformed webhook body");
        }
    }
}
