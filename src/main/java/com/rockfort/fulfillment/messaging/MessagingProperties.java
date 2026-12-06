package com.rockfort.fulfillment.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Retry policy for failed jobs: maxAttempts = first try + retries.
 * Delay before retry n = initialDelay * multiplier^(n-1)   -> 2s, 8s, 32s with the defaults.
 * <p>
 * Note: the delays become queue TTLs when the retry queues are first declared. Changing them
 * later requires deleting those queues (RabbitMQ refuses to redeclare a queue with new arguments).
 */
@ConfigurationProperties("app.messaging.retry")
public record MessagingProperties(int maxAttempts, Duration initialDelay, double multiplier) {

    public int retryTiers() {
        return maxAttempts - 1;
    }

    /** @param tier 1-based retry number */
    public Duration delayForTier(int tier) {
        return Duration.ofMillis((long) (initialDelay.toMillis() * Math.pow(multiplier, tier - 1)));
    }
}
