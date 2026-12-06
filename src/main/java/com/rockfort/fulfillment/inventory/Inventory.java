package com.rockfort.fulfillment.inventory;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

/**
 * Stock of one product in one warehouse.
 * <p>
 * Read-only from Java's point of view: there are deliberately no setters. All changes go
 * through the atomic UPDATE statements in {@link InventoryRepository}, never through
 * "load entity, change field, save".
 */
@Entity
@Table(name = "inventory")
@Getter
@NoArgsConstructor
public class Inventory {

    @Id
    private UUID id;
    private UUID organizationId;
    private UUID warehouseId;
    private UUID productId;
    /** Free to sell. */
    private int available;
    /** Held for orders that are not shipped yet. */
    private int reserved;
    private long version;
    private Instant updatedAt;
}
