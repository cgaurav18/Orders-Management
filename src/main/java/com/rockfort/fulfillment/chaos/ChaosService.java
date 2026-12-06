package com.rockfort.fulfillment.chaos;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * FAULT INJECTION for demonstrating crash recovery.
 * <p>
 * An admin "arms" a crash point (stored in Redis so every worker instance sees it). The next
 * worker that reaches that point on that queue kills its own JVM with {@code Runtime.halt} –
 * no shutdown hooks, no cleanup, exactly like {@code kill -9} or a power cut. Redis DECR makes
 * sure exactly N crashes happen across all workers, then it disarms itself.
 * Disabled unless {@code app.chaos.enabled=true}.
 */
@Slf4j
@Service
public class ChaosService {

    private static final String KEY_POINT = "chaos:crash-point";
    private static final String KEY_REMAINING = "chaos:remaining";

    private final StringRedisTemplate redis;
    private final boolean enabled;

    public ChaosService(StringRedisTemplate redis, @Value("${app.chaos.enabled:false}") boolean enabled) {
        this.redis = redis;
        this.enabled = enabled;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void arm(CrashPoint point, String queue, int times) {
        redis.opsForValue().set(KEY_POINT, point.name() + "@" + queue, Duration.ofMinutes(30));
        redis.opsForValue().set(KEY_REMAINING, String.valueOf(times), Duration.ofMinutes(30));
        log.warn("CHAOS armed: {} crash(es) at {} on {}", times, point, queue);
    }

    public void disarm() {
        redis.delete(KEY_POINT);
        redis.delete(KEY_REMAINING);
    }

    public String armedPoint() {
        return redis.opsForValue().get(KEY_POINT);
    }

    public void maybeCrash(CrashPoint point, String queue) {
        if (!enabled) {
            return;
        }
        String armed;
        try {
            armed = redis.opsForValue().get(KEY_POINT);
        } catch (Exception e) {
            return; // chaos must never break normal processing
        }
        if (!(point.name() + "@" + queue).equals(armed)) {
            return;
        }
        Long left = redis.opsForValue().decrement(KEY_REMAINING);
        if (left == null || left < 0) {
            return;
        }
        if (left == 0) {
            disarm();
        }
        log.error("CHAOS: simulating hard worker crash at {} on {} (JVM halt, like kill -9)", point, queue);
        Runtime.getRuntime().halt(137);
    }
}
