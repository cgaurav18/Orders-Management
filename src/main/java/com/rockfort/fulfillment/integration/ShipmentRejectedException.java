package com.rockfort.fulfillment.integration;

/** The courier permanently refused the shipment (e.g. address not serviceable). Not retried. */
public class ShipmentRejectedException extends RuntimeException {

    public ShipmentRejectedException(String message) {
        super(message);
    }
}
