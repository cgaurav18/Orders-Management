package com.rockfort.fulfillment.common;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Enables @Scheduled (outbox relay, and the background jobs of step 8). */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
