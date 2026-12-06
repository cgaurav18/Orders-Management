package com.rockfort.fulfillment.inventory;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class InventoryDtos {

    private InventoryDtos() {
    }

    /**
     * Manual stock correction. Positive delta = goods received, negative = damage/loss/count correction.
     * Reserved stock cannot be adjusted manually – it belongs to orders.
     */
    public record AdjustmentRequest(@NotNull UUID warehouseId,
                                    @NotNull UUID productId,
                                    @NotNull @Min(-1_000_000) @Max(1_000_000) Integer delta,
                                    @NotBlank @Size(max = 500) String reason) {
    }

    public record InventoryView(UUID id, UUID warehouseId, String warehouseCode, UUID productId, String sku,
                                String productName, int available, int reserved, Instant updatedAt) {
        public int onHand() {
            return available + reserved;
        }
    }

    public record MovementView(UUID id, String warehouseCode, String sku, InventoryMovement.Type type,
                               int availableDelta, int reservedDelta, UUID orderId, String reason,
                               String actor, Instant createdAt) {
    }
}
