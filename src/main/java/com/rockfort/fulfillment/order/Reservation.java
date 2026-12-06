package com.rockfort.fulfillment.order;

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

/**
 * Stock held in one warehouse for one order line. A split order has several rows.
 * <pre>
 *   RESERVED --(shipped)--> SHIPPED
 *   RESERVED --(cancelled / failed / expired)--> RELEASED
 * </pre>
 */
@Entity
@Table(name = "reservations")
@Getter
@Setter
@NoArgsConstructor
public class Reservation extends BaseEntity {

    public enum Status { RESERVED, RELEASED, SHIPPED }

    private UUID orderId;
    private UUID warehouseId;
    private UUID productId;
    private int quantity;

    @Enumerated(EnumType.STRING)
    private Status status = Status.RESERVED;

    /** Unpaid reservations are released after this moment (step 8 scheduler). */
    private Instant expiresAt;

    private Instant updatedAt = Instant.now();

    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }
}
