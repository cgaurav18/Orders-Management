package com.rockfort.fulfillment.integration;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Port to an external payment provider. The demo uses {@code SimulatedPaymentGateway}; a real
 * deployment would plug in an HTTP client for Razorpay/Stripe/etc. behind the same interface.
 * <p>
 * Contract:
 * <ul>
 *   <li>{@code reference} (our payment id) is the provider IDEMPOTENCY KEY: calling charge twice
 *       with the same reference never charges twice, it returns the same payment.</li>
 *   <li>temporary problems (timeout, 5xx) -> {@link ProviderUnavailableException} -> retried</li>
 *   <li>a decline is a normal RESULT, not an exception (retrying would not help)</li>
 * </ul>
 */
public interface PaymentGateway {

    enum Outcome { SUCCEEDED, DECLINED, PENDING }

    record ChargeRequest(UUID reference, BigDecimal amount, String currency, String customerEmail) {
    }

    record ChargeResult(String providerPaymentId, Outcome outcome, String declineReason, Instant occurredAt) {
    }

    String name();

    ChargeResult charge(ChargeRequest request);

    /** Ask the provider for the current state (used when a webhook never arrives). */
    ChargeResult fetchStatus(String providerPaymentId);

    void refund(UUID reference, String providerPaymentId, BigDecimal amount);
}
