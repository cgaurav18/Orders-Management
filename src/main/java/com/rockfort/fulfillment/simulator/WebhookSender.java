package com.rockfort.fulfillment.simulator;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rockfort.fulfillment.common.Correlation;
import com.rockfort.fulfillment.webhook.WebhookSignature;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The simulated providers' outgoing webhook delivery: signs the body with the provider's secret
 * and POSTs it to our public webhook endpoint (through the load balancer, like a real provider).
 * <p>
 * Delivery is best-effort with a few retries, exactly like real providers – which is why our side
 * also has schedulers that poll the provider for anything still unresolved (step 8).
 */
@Slf4j
@Component
public class WebhookSender {

    private final ScheduledExecutorService scheduler =
            Executors.newScheduledThreadPool(2, Thread.ofVirtual().name("sim-webhook-", 0).factory());
    private final RestClient rest;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final Map<String, String> secrets;

    public WebhookSender(ObjectMapper objectMapper,
                         @Value("${app.simulator.webhook-base-url:http://localhost:8080}") String baseUrl,
                         @Value("${app.webhooks.payment-secret}") String paymentSecret,
                         @Value("${app.webhooks.shipping-secret}") String shippingSecret) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(5));
        this.rest = RestClient.builder().requestFactory(factory).build();
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl;
        this.secrets = Map.of("payment", paymentSecret, "shipping", shippingSecret);
    }

    /** @param provider "payment" or "shipping" (selects URL path and secret) */
    public void schedule(String provider, Map<String, Object> event, Duration delay) {
        String correlationId = Correlation.current().toString();
        scheduler.schedule(() -> deliver(provider, event, correlationId, 1), delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void deliver(String provider, Map<String, Object> event, String correlationId, int attempt) {
        try {
            byte[] body = objectMapper.writeValueAsBytes(event);
            long ts = Instant.now().getEpochSecond();
            String response = rest.post()
                    .uri(baseUrl + "/api/v1/webhooks/" + provider)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(WebhookSignature.H_TIMESTAMP, String.valueOf(ts))
                    .header(WebhookSignature.H_SIGNATURE, WebhookSignature.sign(secrets.get(provider), ts, body))
                    .header(Correlation.HEADER, correlationId)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            log.info("SIM webhook {} {} delivered -> {}", provider, event.get("type"), response);
        } catch (Exception e) {
            if (attempt < 3) {
                log.warn("SIM webhook {} {} failed (attempt {}), retrying: {}", provider, event.get("type"), attempt, e.getMessage());
                scheduler.schedule(() -> deliver(provider, event, correlationId, attempt + 1), 2L * attempt, TimeUnit.SECONDS);
            } else {
                log.error("SIM webhook {} {} given up after {} attempts", provider, event.get("type"), attempt);
            }
        }
    }

    @PreDestroy
    void shutdown() {
        scheduler.shutdownNow();
    }
}
