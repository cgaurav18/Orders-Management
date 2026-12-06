package com.rockfort.fulfillment;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Single deployable, two runtime roles:
 * <ul>
 *   <li>{@code api}    – HTTP API, webhooks, outbox relay, schedulers</li>
 *   <li>{@code worker} – RabbitMQ consumers (reservation, payment, shipment, notification)</li>
 * </ul>
 * The role is chosen with {@code SPRING_PROFILES_ACTIVE}; both roles are stateless so any
 * number of instances can run behind the load balancer / on the same queues.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@ConfigurationPropertiesScan
public class FulfillmentApplication {

    public static void main(String[] args) {
        SpringApplication.run(FulfillmentApplication.class, args);
    }
}
