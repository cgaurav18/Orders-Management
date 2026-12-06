package com.rockfort.fulfillment.inventory;

import com.rockfort.fulfillment.catalog.Product;
import com.rockfort.fulfillment.catalog.ProductRepository;
import com.rockfort.fulfillment.common.ApiException;
import com.rockfort.fulfillment.common.PageResponse;
import com.rockfort.fulfillment.inventory.InventoryDtos.AdjustmentRequest;
import com.rockfort.fulfillment.inventory.InventoryDtos.InventoryView;
import com.rockfort.fulfillment.inventory.InventoryDtos.MovementView;
import com.rockfort.fulfillment.security.AuthPrincipal;
import com.rockfort.fulfillment.security.CurrentUser;
import com.rockfort.fulfillment.security.Role;
import com.rockfort.fulfillment.warehouse.Warehouse;
import com.rockfort.fulfillment.warehouse.WarehouseService;
import jakarta.persistence.EntityManager;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * The only place that changes stock. Every change =
 *   1) one atomic conditional UPDATE on {@code inventory}
 *   2) one row in the {@code inventory_movements} ledger
 * both in the same transaction, so the ledger always explains the current numbers.
 */
@Service
public class InventoryService {

    private final InventoryRepository inventory;
    private final InventoryMovementRepository movements;
    private final ProductRepository products;
    private final WarehouseService warehouseService;
    private final EntityManager entityManager;

    public InventoryService(InventoryRepository inventory, InventoryMovementRepository movements,
                            ProductRepository products, WarehouseService warehouseService,
                            EntityManager entityManager) {
        this.inventory = inventory;
        this.movements = movements;
        this.products = products;
        this.warehouseService = warehouseService;
        this.entityManager = entityManager;
    }

    // ------------------------------------------------------------------ API operations

    @Transactional
    public Inventory adjust(AdjustmentRequest req) {
        if (req.delta() == 0) {
            throw ApiException.badRequest("delta must not be 0");
        }
        // tenant + warehouse-manager scoping: 404 if the caller may not touch this warehouse
        Warehouse wh = warehouseService.loadAccessible(req.warehouseId());
        // the product must belong to the SAME organization as the warehouse
        Product product = products.findById(req.productId())
                .filter(p -> p.getOrganizationId().equals(wh.getOrganizationId()))
                .orElseThrow(() -> ApiException.notFound("Product"));

        inventory.insertIfMissing(wh.getOrganizationId(), wh.getId(), product.getId());
        Inventory row = inventory.findByWarehouseIdAndProductId(wh.getId(), product.getId()).orElseThrow();

        if (inventory.adjustAvailable(row.getId(), req.delta()) == 0) {
            throw ApiException.conflict("Adjustment would make available stock negative (available="
                    + row.getAvailable() + ", delta=" + req.delta() + ")");
        }
        record(row, InventoryMovement.Type.ADJUSTMENT, req.delta(), 0, null, req.reason(), CurrentUser.get().name());
        entityManager.refresh(row); // re-read the numbers the UPDATE statement just changed
        return row;
    }

    @Transactional(readOnly = true)
    public PageResponse<InventoryView> list(UUID requestedOrgId, UUID warehouseId, UUID productId, Pageable pageable) {
        UUID orgId = CurrentUser.resolveOrg(requestedOrgId);
        return PageResponse.of(inventory.list(orgId, scopeWarehouse(warehouseId), productId, pageable));
    }

    @Transactional(readOnly = true)
    public PageResponse<MovementView> movements(UUID requestedOrgId, UUID warehouseId, UUID productId,
                                                UUID orderId, Pageable pageable) {
        UUID orgId = CurrentUser.resolveOrg(requestedOrgId);
        return PageResponse.of(movements.list(orgId, scopeWarehouse(warehouseId), productId, orderId, pageable));
    }

    // ------------------------------------------------------------------ used by order workers (step 6)
    // MANDATORY propagation: these must run inside the caller's transaction, so that the stock
    // change, the ledger row and the order status change commit (or roll back) together.

    /** @return true if reserved, false if not enough available stock. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean reserve(UUID warehouseId, UUID productId, int qty, UUID orderId, String actor) {
        if (inventory.reserve(warehouseId, productId, qty) == 0) {
            return false;
        }
        Inventory row = inventory.findByWarehouseIdAndProductId(warehouseId, productId).orElseThrow();
        record(row, InventoryMovement.Type.RESERVE, -qty, qty, orderId, "reserved for order", actor);
        return true;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void release(UUID warehouseId, UUID productId, int qty, UUID orderId, String reason, String actor) {
        if (inventory.release(warehouseId, productId, qty) == 0) {
            throw new IllegalStateException("Cannot release " + qty + ": reserved stock too low");
        }
        Inventory row = inventory.findByWarehouseIdAndProductId(warehouseId, productId).orElseThrow();
        record(row, InventoryMovement.Type.RELEASE, qty, -qty, orderId, reason, actor);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void ship(UUID warehouseId, UUID productId, int qty, UUID orderId, String actor) {
        if (inventory.ship(warehouseId, productId, qty) == 0) {
            throw new IllegalStateException("Cannot ship " + qty + ": reserved stock too low");
        }
        Inventory row = inventory.findByWarehouseIdAndProductId(warehouseId, productId).orElseThrow();
        record(row, InventoryMovement.Type.SHIP, 0, -qty, orderId, "shipped", actor);
    }

    // ------------------------------------------------------------------ helpers

    private void record(Inventory row, InventoryMovement.Type type, int availableDelta, int reservedDelta,
                        UUID orderId, String reason, String actor) {
        InventoryMovement m = new InventoryMovement();
        m.setOrganizationId(row.getOrganizationId());
        m.setInventoryId(row.getId());
        m.setType(type);
        m.setAvailableDelta(availableDelta);
        m.setReservedDelta(reservedDelta);
        m.setOrderId(orderId);
        m.setReason(reason);
        m.setActor(actor);
        movements.save(m);
    }

    /** A warehouse manager is always pinned to their own warehouse, whatever they ask for. */
    private UUID scopeWarehouse(UUID requested) {
        AuthPrincipal p = CurrentUser.get();
        if (p.role() == Role.WAREHOUSE_MANAGER) {
            if (requested != null && !requested.equals(p.warehouseId())) {
                throw ApiException.notFound("Warehouse");
            }
            return p.warehouseId();
        }
        return requested;
    }
}
