package com.rockfort.fulfillment.simulator;

import com.rockfort.fulfillment.integration.PaymentGateway;
import com.rockfort.fulfillment.integration.ProviderUnavailableException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Fake payment provider "SimPay". Its state lives in Redis so every API/worker instance talks to
 * the same "provider". Behaviour is chosen by a tag in the customer e-mail (see README):
 * <pre>
 *   +pay_decline        declined immediately
 *   +pay_delay          PENDING, success webhook ~6s later
 *   +pay_delay_fail     PENDING, failure webhook later
 *   +pay_webhook_chaos  success webhook twice (duplicate) + an OLDER failure event (out of order)
 *   +pay_lost_webhook   PENDING, webhook never sent -> only polling resolves it
 *   +pay_flaky          first 2 calls time out, then OK
 *   +pay_down           always unavailable
 * </pre>
 */
@Slf4j
@Component
public class SimulatedPaymentGateway implements PaymentGateway {

    static final Duration SETTLE_DELAY = Duration.ofSeconds(6);

    private final StringRedisTemplate redis;
    private final WebhookSender webhooks;

    public SimulatedPaymentGateway(StringRedisTemplate redis, WebhookSender webhooks) {
        this.redis = redis;
        this.webhooks = webhooks;
    }

    @Override
    public String name() {
        return "SIMPAY";
    }

    @Override
    public ChargeResult charge(ChargeRequest req) {
        String email = req.customerEmail();
        if (email.contains("+pay_down")) {
            throw new ProviderUnavailableException("SimPay: 503 Service Unavailable");
        }
        if (email.contains("+pay_flaky") && increment("sim:flaky:pay:" + req.reference()) <= 2) {
            throw new ProviderUnavailableException("SimPay: read timeout");
        }
        latency();

        // provider-side idempotency: same reference -> same payment, never a second charge
        String idemKey = "sim:pay:ref:" + req.reference();
        String existing = redis.opsForValue().get(idemKey);
        if (existing != null) {
            log.info("SIM SimPay: idempotent replay for reference {} -> {}", req.reference(), existing);
            return fetchStatus(existing);
        }

        String pid = "pay_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        Instant now = Instant.now();
        Outcome finalOutcome = Outcome.SUCCEEDED;
        String reason = null;
        Instant settleAt = now;
        if (email.contains("+pay_decline") || email.contains("+pay_delay_fail")) {
            finalOutcome = Outcome.DECLINED;
            reason = "card declined: insufficient funds";
        }
        boolean delayed = email.contains("+pay_delay") || email.contains("+pay_webhook_chaos")
                || email.contains("+pay_lost_webhook");
        if (delayed) {
            settleAt = now.plus(SETTLE_DELAY);
        }

        storePaymentState(redis, pid, req.reference(), finalOutcome, reason, settleAt, req.amount());
        Boolean won = redis.opsForValue().setIfAbsent(idemKey, pid);
        if (!Boolean.TRUE.equals(won)) {
            return fetchStatus(redis.opsForValue().get(idemKey)); // a concurrent identical call won
        }

        if (delayed && !email.contains("+pay_lost_webhook")) {
            String type = finalOutcome == Outcome.SUCCEEDED ? "payment.succeeded" : "payment.failed";
            Map<String, Object> event = event(type, settleAt, pid, req.reference(), reason);
            webhooks.schedule("payment", event, SETTLE_DELAY);
            if (email.contains("+pay_webhook_chaos")) {
                webhooks.schedule("payment", event, SETTLE_DELAY.plusSeconds(1));                 // exact duplicate
                webhooks.schedule("payment", event("payment.failed", settleAt.minusSeconds(3), pid,  // older event, arrives last
                        req.reference(), "stale event"), SETTLE_DELAY.plusSeconds(2));
            }
        }
        log.info("SIM SimPay: charge {} {} for reference {} -> {}", req.amount(), req.currency(), req.reference(),
                delayed ? "PENDING" : finalOutcome);
        return new ChargeResult(pid, delayed ? Outcome.PENDING : finalOutcome, delayed ? null : reason, now);
    }

    /** The provider's internal record of a payment (also used by the demo seeder). */
    public static void storePaymentState(StringRedisTemplate redis, String pid, UUID reference, Outcome finalOutcome,
                                         String reason, Instant settleAt, BigDecimal amount) {
        redis.opsForHash().putAll("sim:pay:" + pid, Map.of(
                "reference", reference.toString(),
                "final", finalOutcome.name(),
                "reason", reason == null ? "" : reason,
                "settleAt", String.valueOf(settleAt.toEpochMilli()),
                "amount", amount.toPlainString()));
    }

    public static void storePaymentReference(StringRedisTemplate redis, UUID reference, String pid) {
        redis.opsForValue().set("sim:pay:ref:" + reference, pid);
    }

    @Override
    public ChargeResult fetchStatus(String providerPaymentId) {
        Map<Object, Object> p = redis.opsForHash().entries("sim:pay:" + providerPaymentId);
        if (p.isEmpty()) {
            throw new ProviderUnavailableException("SimPay: unknown payment " + providerPaymentId);
        }
        Instant settleAt = Instant.ofEpochMilli(Long.parseLong((String) p.get("settleAt")));
        if (Instant.now().isBefore(settleAt)) {
            return new ChargeResult(providerPaymentId, Outcome.PENDING, null, Instant.now());
        }
        String reason = (String) p.get("reason");
        return new ChargeResult(providerPaymentId, Outcome.valueOf((String) p.get("final")),
                reason == null || reason.isEmpty() ? null : reason, settleAt);
    }

    @Override
    public void refund(UUID reference, String providerPaymentId, BigDecimal amount) {
        latency();
        Boolean first = redis.opsForValue().setIfAbsent("sim:refund:" + reference, providerPaymentId);
        log.info("SIM SimPay: refund {} for {} {}", amount, providerPaymentId,
                Boolean.TRUE.equals(first) ? "executed" : "(already refunded, idempotent)");
    }

    private Map<String, Object> event(String type, Instant created, String pid, UUID reference, String reason) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("paymentId", pid);
        data.put("reference", reference.toString());
        if (reason != null) data.put("reason", reason);
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("id", "evt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        event.put("type", type);
        event.put("created", created.toString());
        event.put("data", data);
        return event;
    }

    private long increment(String key) {
        Long v = redis.opsForValue().increment(key);
        redis.expire(key, Duration.ofHours(1));
        return v == null ? 1 : v;
    }

    private static void latency() {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(30, 150));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
