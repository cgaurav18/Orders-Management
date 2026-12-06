package com.rockfort.fulfillment.shipping;

import com.rockfort.fulfillment.common.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/** One parcel = one (order, warehouse). A split order has several shipments. */
@Entity
@Table(name = "shipments")
@Getter
@Setter
@NoArgsConstructor
public class Shipment extends BaseEntity {

    /** Declared in lifecycle order: a status may only move to a LATER one (ordinal = rank). */
    public enum Status {
        PENDING, CREATED, IN_TRANSIT, DELIVERED, FAILED;

        public boolean isFinal() {
            return this == DELIVERED || this == FAILED;
        }
    }

    private UUID orderId;
    private UUID warehouseId;
    private String provider;
    private String providerShipmentId;
    private String trackingNumber;

    @Enumerated(EnumType.STRING)
    private Status status = Status.PENDING;

    private int attempts;
    private String lastError;
    private Instant lastEventAt;
    private Instant updatedAt = Instant.now();

    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }
}
