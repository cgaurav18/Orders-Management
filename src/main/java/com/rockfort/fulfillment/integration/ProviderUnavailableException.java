package com.rockfort.fulfillment.integration;

/** Temporary provider failure (timeout, 503 ...). Retried with exponential backoff. */
public class ProviderUnavailableException extends RuntimeException {

    public ProviderUnavailableException(String message) {
        super(message);
    }
}
