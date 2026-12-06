package com.rockfort.fulfillment.inventory;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

public interface InventoryMovementRepository extends JpaRepository<InventoryMovement, UUID> {

    @Query("""
            select new com.rockfort.fulfillment.inventory.InventoryDtos$MovementView(
                     m.id, w.code, p.sku, m.type, m.availableDelta, m.reservedDelta,
                     m.orderId, m.reason, m.actor, m.createdAt)
              from InventoryMovement m, Inventory i, Warehouse w, Product p
             where i.id = m.inventoryId and w.id = i.warehouseId and p.id = i.productId
               and m.organizationId = :orgId
               and (:warehouseId is null or i.warehouseId = :warehouseId)
               and (:productId is null or i.productId = :productId)
               and (:orderId is null or m.orderId = :orderId)
             order by m.createdAt desc
            """)
    Page<InventoryDtos.MovementView> list(@Param("orgId") UUID orgId,
                                          @Param("warehouseId") UUID warehouseId,
                                          @Param("productId") UUID productId,
                                          @Param("orderId") UUID orderId,
                                          Pageable pageable);
}
