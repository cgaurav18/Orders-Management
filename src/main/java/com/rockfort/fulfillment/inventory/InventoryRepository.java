package com.rockfort.fulfillment.inventory;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * CONCURRENCY CONTROL FOR STOCK
 * <p>
 * Every change is a single conditional UPDATE. Postgres locks the row for the duration
 * of the statement, evaluates the WHERE clause against the latest committed value, and
 * either applies the change or touches 0 rows. So two workers reserving the last unit at
 * the same moment cannot both succeed – one gets "1 row updated", the other "0 rows".
 * The CHECK (available >= 0) constraint is a second safety net.
 * <p>
 * Each method returns the number of updated rows: 1 = success, 0 = not enough stock.
 * <p>
 * NOTE: deliberately NO {@code clearAutomatically}. Clearing the persistence context after an
 * UPDATE would detach every entity the caller holds (e.g. the Order a worker is about to move to
 * INVENTORY_RESERVED), and changes to detached entities are silently never saved. Callers that
 * need the fresh numbers refresh just that row ({@code EntityManager.refresh}).
 */
public interface InventoryRepository extends JpaRepository<Inventory, UUID> {

    Optional<Inventory> findByWarehouseIdAndProductId(UUID warehouseId, UUID productId);

    /** All stock rows for the given products (allocation engine input). */
    List<Inventory> findByOrganizationIdAndProductIdIn(UUID organizationId, Collection<UUID> productIds);

    /** Create the (warehouse, product) row if it does not exist yet – race-free thanks to ON CONFLICT. */
    @Modifying
    @Query(value = """
            INSERT INTO inventory (organization_id, warehouse_id, product_id)
            VALUES (:orgId, :warehouseId, :productId)
            ON CONFLICT (warehouse_id, product_id) DO NOTHING
            """, nativeQuery = true)
    void insertIfMissing(@Param("orgId") UUID orgId,
                         @Param("warehouseId") UUID warehouseId,
                         @Param("productId") UUID productId);

    /** Manual adjustment (+ receive stock, - damage/loss). Fails if available would go negative. */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            UPDATE inventory
               SET available = available + :delta, version = version + 1, updated_at = now()
             WHERE id = :id AND available + :delta >= 0
            """, nativeQuery = true)
    int adjustAvailable(@Param("id") UUID id, @Param("delta") int delta);

    /** available -> reserved, only if enough is available. */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            UPDATE inventory
               SET available = available - :qty, reserved = reserved + :qty,
                   version = version + 1, updated_at = now()
             WHERE warehouse_id = :warehouseId AND product_id = :productId AND available >= :qty
            """, nativeQuery = true)
    int reserve(@Param("warehouseId") UUID warehouseId, @Param("productId") UUID productId, @Param("qty") int qty);

    /** reserved -> available (order cancelled / reservation expired). */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            UPDATE inventory
               SET available = available + :qty, reserved = reserved - :qty,
                   version = version + 1, updated_at = now()
             WHERE warehouse_id = :warehouseId AND product_id = :productId AND reserved >= :qty
            """, nativeQuery = true)
    int release(@Param("warehouseId") UUID warehouseId, @Param("productId") UUID productId, @Param("qty") int qty);

    /** reserved -> gone (goods physically left the warehouse). */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            UPDATE inventory
               SET reserved = reserved - :qty, version = version + 1, updated_at = now()
             WHERE warehouse_id = :warehouseId AND product_id = :productId AND reserved >= :qty
            """, nativeQuery = true)
    int ship(@Param("warehouseId") UUID warehouseId, @Param("productId") UUID productId, @Param("qty") int qty);

    /** Readable listing: stock rows joined with warehouse code and SKU. */
    @Query("""
            select new com.rockfort.fulfillment.inventory.InventoryDtos$InventoryView(
                     i.id, w.id, w.code, p.id, p.sku, p.name, i.available, i.reserved, i.updatedAt)
              from Inventory i, Warehouse w, Product p
             where w.id = i.warehouseId and p.id = i.productId
               and i.organizationId = :orgId
               and (:warehouseId is null or i.warehouseId = :warehouseId)
               and (:productId is null or i.productId = :productId)
            """)
    Page<InventoryDtos.InventoryView> list(@Param("orgId") UUID orgId,
                                           @Param("warehouseId") UUID warehouseId,
                                           @Param("productId") UUID productId,
                                           Pageable pageable);
}
