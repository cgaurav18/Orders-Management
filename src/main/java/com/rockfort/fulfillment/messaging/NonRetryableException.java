package com.rockfort.fulfillment.messaging;

/**
 * Throw from a consumer when retrying cannot help (malformed message, unknown event version,
 * business rule permanently violated). The job goes straight to the dead-letter queue.
 * Every other exception is treated as temporary and retried with backoff.
 */
public class NonRetryableException extends RuntimeException {

    public NonRetryableException(String message) {
        super(message);
    }

    public NonRetryableException(String message, Throwable cause) {
        super(message, cause);
    }
}
