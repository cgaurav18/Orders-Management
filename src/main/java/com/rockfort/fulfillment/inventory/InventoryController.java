package com.rockfort.fulfillment.inventory;

import com.rockfort.fulfillment.common.PageResponse;
import com.rockfort.fulfillment.inventory.InventoryDtos.AdjustmentRequest;
import com.rockfort.fulfillment.inventory.InventoryDtos.InventoryView;
import com.rockfort.fulfillment.inventory.InventoryDtos.MovementView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@Tag(name = "Inventory")
@RestController
@RequestMapping("/api/v1/inventory")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','ORG_ADMIN','WAREHOUSE_MANAGER')")
public class InventoryController {

    private final InventoryService service;

    public InventoryController(InventoryService service) {
        this.service = service;
    }

    @Operation(summary = "Stock levels per warehouse and product (available / reserved / onHand)")
    @GetMapping
    public PageResponse<InventoryView> list(@RequestParam(required = false) UUID organizationId,
                                            @RequestParam(required = false) UUID warehouseId,
                                            @RequestParam(required = false) UUID productId,
                                            @RequestParam(defaultValue = "0") int page,
                                            @RequestParam(defaultValue = "50") int size) {
        var pageable = PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, 200), Sort.by("updatedAt").descending());
        return service.list(organizationId, warehouseId, productId, pageable);
    }

    @Operation(summary = "Manually adjust available stock (receive goods, damage, stock count)",
            description = "Atomic: concurrent adjustments never lose updates and stock can never go negative. "
                    + "Every adjustment is written to the movement ledger.")
    @PostMapping("/adjustments")
    public InventoryView adjust(@Valid @RequestBody AdjustmentRequest req) {
        Inventory i = service.adjust(req);
        return service.list(i.getOrganizationId(), i.getWarehouseId(), i.getProductId(), PageRequest.of(0, 1))
                .content().getFirst();
    }

    @Operation(summary = "Inventory movement history (append-only ledger), newest first")
    @GetMapping("/movements")
    public PageResponse<MovementView> movements(@RequestParam(required = false) UUID organizationId,
                                                @RequestParam(required = false) UUID warehouseId,
                                                @RequestParam(required = false) UUID productId,
                                                @RequestParam(required = false) UUID orderId,
                                                @RequestParam(defaultValue = "0") int page,
                                                @RequestParam(defaultValue = "50") int size) {
        return service.movements(organizationId, warehouseId, productId, orderId,
                PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, 200)));
    }
}
