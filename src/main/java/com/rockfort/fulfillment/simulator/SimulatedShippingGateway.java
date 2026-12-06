package com.rockfort.fulfillment.simulator;

import com.rockfort.fulfillment.integration.ProviderUnavailableException;
import com.rockfort.fulfillment.integration.ShipmentRejectedException;
import com.rockfort.fulfillment.integration.ShippingGateway;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Fake courier "SimShip". After a shipment is created it reports IN_TRANSIT after ~3s and
 * DELIVERED after ~8s via signed webhooks. Tags in the customer e-mail:
 * <pre>
 *   +ship_flaky         first 2 calls fail, then OK
 *   +ship_reject        address not serviceable (permanent)
 *   +ship_out_of_order  DELIVERED webhook is sent BEFORE the (older) IN_TRANSIT one
 *   +ship_dup           every webhook is sent twice
 * </pre>
 */
@Slf4j
@Component
public class SimulatedShippingGateway implements ShippingGateway {

    static final Duration IN_TRANSIT_AFTER = Duration.ofSeconds(3);
    static final Duration DELIVERED_AFTER = Duration.ofSeconds(8);

    private final StringRedisTemplate redis;
    private final WebhookSender webhooks;

    public SimulatedShippingGateway(StringRedisTemplate redis, WebhookSender webhooks) {
        this.redis = redis;
        this.webhooks = webhooks;
    }

    @Override
    public String name() {
        return "SIMSHIP";
    }

    @Override
    public ShipmentResult createShipment(ShipmentRequest req) {
        String email = req.customerEmail();
        if (email.contains("+ship_flaky")) {
            Long n = redis.opsForValue().increment("sim:flaky:ship:" + req.reference());
            if (n != null && n <= 2) {
                throw new ProviderUnavailableException("SimShip: 502 Bad Gateway");
            }
        }
        if (email.contains("+ship_reject")) {
            throw new ShipmentRejectedException("SimShip: address not serviceable in region " + req.region());
        }
        latency();

        String idemKey = "sim:ship:ref:" + req.reference();
        String existing = redis.opsForValue().get(idemKey);
        if (existing != null) {
            Map<Object, Object> s = redis.opsForHash().entries("sim:ship:" + existing);
            return new ShipmentResult(existing, (String) s.get("tracking"));
        }

        String sid = "shp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String tracking = "SIM" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L);
        Instant now = Instant.now();
        Instant inTransitAt = now.plus(IN_TRANSIT_AFTER);
        Instant deliveredAt = now.plus(DELIVERED_AFTER);
        storeShipmentState(redis, sid, req.reference(), tracking, inTransitAt, deliveredAt);
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(idemKey, sid))) {
            String winner = redis.opsForValue().get(idemKey);
            return new ShipmentResult(winner, (String) redis.opsForHash().get("sim:ship:" + winner, "tracking"));
        }

        var inTransit = event("shipment.in_transit", inTransitAt, sid, tracking, req.reference());
        var delivered = event("shipment.delivered", deliveredAt, sid, tracking, req.reference());
        boolean outOfOrder = email.contains("+ship_out_of_order");
        webhooks.schedule("shipping", inTransit, outOfOrder ? DELIVERED_AFTER.plusSeconds(2) : IN_TRANSIT_AFTER);
        webhooks.schedule("shipping", delivered, DELIVERED_AFTER);
        if (email.contains("+ship_dup")) {
            webhooks.schedule("shipping", inTransit, IN_TRANSIT_AFTER.plusMillis(500));
            webhooks.schedule("shipping", delivered, DELIVERED_AFTER.plusMillis(500));
        }
        log.info("SIM SimShip: shipment {} created for reference {} (tracking {})", sid, req.reference(), tracking);
        return new ShipmentResult(sid, tracking);
    }

    /** The courier's internal record of a parcel (also used by the demo seeder). */
    public static void storeShipmentState(StringRedisTemplate redis, String sid, UUID reference, String tracking,
                                          Instant inTransitAt, Instant deliveredAt) {
        redis.opsForHash().putAll("sim:ship:" + sid, Map.of(
                "reference", reference.toString(), "tracking", tracking,
                "inTransitAt", String.valueOf(inTransitAt.toEpochMilli()),
                "deliveredAt", String.valueOf(deliveredAt.toEpochMilli())));
    }

    /** reference -> provider id (the courier's idempotency record). Kept separate on purpose:
     *  createShipment uses SETNX on this key to detect a concurrent duplicate call. */
    public static void storeShipmentReference(StringRedisTemplate redis, UUID reference, String sid) {
        redis.opsForValue().set("sim:ship:ref:" + reference, sid);
    }

    @Override
    public StatusResult fetchStatus(String providerShipmentId) {
        Map<Object, Object> s = redis.opsForHash().entries("sim:ship:" + providerShipmentId);
        if (s.isEmpty()) {
            throw new ProviderUnavailableException("SimShip: unknown shipment " + providerShipmentId);
        }
        Instant now = Instant.now();
        Instant deliveredAt = Instant.ofEpochMilli(Long.parseLong((String) s.get("deliveredAt")));
        Instant inTransitAt = Instant.ofEpochMilli(Long.parseLong((String) s.get("inTransitAt")));
        if (!now.isBefore(deliveredAt)) return new StatusResult(Status.DELIVERED, deliveredAt);
        if (!now.isBefore(inTransitAt)) return new StatusResult(Status.IN_TRANSIT, inTransitAt);
        return new StatusResult(Status.CREATED, now);
    }

    private Map<String, Object> event(String type, Instant created, String sid, String tracking, UUID reference) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("shipmentId", sid);
        data.put("trackingNumber", tracking);
        data.put("reference", reference.toString());
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("id", "evt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        event.put("type", type);
        event.put("created", created.toString());
        event.put("data", data);
        return event;
    }

    private static void latency() {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(30, 150));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
