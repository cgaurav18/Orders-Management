package com.rockfort.fulfillment.payment;

import com.rockfort.fulfillment.common.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** One payment per order (UNIQUE order_id). Our id doubles as the provider idempotency key. */
@Entity
@Table(name = "payments")
@Getter
@Setter
@NoArgsConstructor
public class Payment extends BaseEntity {

    public enum Status {
        PENDING, CONFIRMED, FAILED, REFUNDED;

        /** A decided payment never goes back (late / duplicate provider events are ignored). */
        public boolean isDecided() {
            return this != PENDING;
        }
    }

    private UUID orderId;
    private String provider;
    private String providerPaymentId;

    @Enumerated(EnumType.STRING)
    private Status status = Status.PENDING;

    private BigDecimal amount;
    private int attempts;
    private String lastError;
    /** Provider timestamp of the newest event applied – older events are stale. */
    private Instant lastEventAt;
    private Instant updatedAt = Instant.now();

    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }
}
