package com.rockfort.fulfillment.common;

import org.slf4j.MDC;

import java.util.UUID;

/**
 * Correlation id = one id that follows a business flow everywhere: HTTP request ->
 * order row -> outbox event -> RabbitMQ message -> worker logs -> webhook handling.
 * It lives in the SLF4J MDC so every log line of the current thread carries it.
 */
public final class Correlation {

    public static final String HEADER = "X-Correlation-Id";
    public static final String MDC_KEY = "correlationId";

    private Correlation() {
    }

    /** Current id, or a fresh one if none is set (e.g. in a scheduled job). */
    public static UUID current() {
        String value = MDC.get(MDC_KEY);
        if (value != null) {
            try {
                return UUID.fromString(value);
            } catch (IllegalArgumentException ignored) {
                // fall through
            }
        }
        return UUID.randomUUID();
    }

    public static void set(UUID id) {
        MDC.put(MDC_KEY, id.toString());
    }

    public static void clear() {
        MDC.remove(MDC_KEY);
    }
}
