package com.rockfort.fulfillment.outbox;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/** A domain event waiting to be (or already) published to RabbitMQ. */
@Entity
@Table(name = "outbox_events")
@Getter
@Setter
@NoArgsConstructor
public class OutboxEvent {

    /** Event id – becomes the RabbitMQ message id, consumers de-duplicate on it. */
    @Id
    private UUID id;
    private UUID organizationId;
    private String aggregateType;
    private UUID aggregateId;
    private String eventType;
    private int eventVersion;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private String payload;

    private UUID correlationId;
    private Instant createdAt;
    private Instant publishedAt;
    private int publishAttempts;
    private String lastError;
}
