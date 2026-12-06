package com.rockfort.fulfillment.inventory;

import com.rockfort.fulfillment.common.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/** One line in the append-only stock ledger (the DB user cannot UPDATE/DELETE it). */
@Entity
@Table(name = "inventory_movements")
@Getter
@Setter
@NoArgsConstructor
public class InventoryMovement extends BaseEntity {

    public enum Type { ADJUSTMENT, RESERVE, RELEASE, SHIP }

    private UUID organizationId;
    private UUID inventoryId;

    @Enumerated(EnumType.STRING)
    private Type type;

    private int availableDelta;
    private int reservedDelta;
    private UUID orderId;
    private String reason;
    private String actor;
}
