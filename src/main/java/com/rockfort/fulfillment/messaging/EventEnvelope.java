package com.rockfort.fulfillment.messaging;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/**
 * The JSON body of every message on the bus. Metadata is standard for all events;
 * {@code payload} is event-specific (e.g. OrderCreatedV1).
 *
 * @param eventId       unique per event – consumers de-duplicate on it (idempotent consumer)
 * @param eventVersion  payload schema version – lets producers evolve payloads safely
 * @param correlationId follows the order through every service and log line
 */
public record EventEnvelope(UUID eventId,
                            String eventType,
                            int eventVersion,
                            Instant occurredAt,
                            UUID correlationId,
                            UUID organizationId,
                            String aggregateType,
                            UUID aggregateId,
                            JsonNode payload) {
}
