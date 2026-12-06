package com.rockfort.fulfillment.order;

import com.rockfort.fulfillment.common.ApiException;
import org.springframework.http.HttpStatus;

/** Thrown when someone tries a transition the state machine does not allow (HTTP 409). */
public class InvalidTransitionException extends ApiException {

    public InvalidTransitionException(OrderStatus from, OrderStatus to) {
        super(HttpStatus.CONFLICT, "Invalid order transition " + from + " -> " + to);
    }
}
