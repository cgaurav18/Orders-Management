package com.rockfort.fulfillment.warehouse;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class WarehouseDtos {

    private WarehouseDtos() {
    }

    public record CreateWarehouseRequest(
            @NotBlank @Pattern(regexp = "^[A-Za-z0-9-]{2,30}$", message = "letters, digits and '-' only (2-30)") String code,
            @NotBlank @Size(max = 200) String name,
            @NotBlank @Size(max = 100) String city,
            @NotBlank @Pattern(regexp = "^[A-Za-z]{2}$", message = "ISO 3166 alpha-2, e.g. IN") String country,
            @Min(1) @Max(10_000) Integer priority,
            @NotNull @Size(min = 1, max = 50)
            List<@Pattern(regexp = "^[A-Za-z0-9-]{2,10}$", message = "region code, e.g. MH") String> deliveryRegions,
            UUID organizationId) {
    }

    public record UpdateWarehouseRequest(
            @NotBlank @Size(max = 200) String name,
            @NotBlank @Size(max = 100) String city,
            @NotNull @Min(1) @Max(10_000) Integer priority,
            @NotNull @Size(min = 1, max = 50)
            List<@Pattern(regexp = "^[A-Za-z0-9-]{2,10}$", message = "region code, e.g. MH") String> deliveryRegions) {
    }

    public record StatusRequest(@NotNull Warehouse.Status status) {
    }

    public record WarehouseResponse(UUID id, UUID organizationId, String code, String name, String city,
                                    String country, Warehouse.Status status, int priority,
                                    List<String> deliveryRegions, Instant createdAt, Instant updatedAt) {
        static WarehouseResponse from(Warehouse w) {
            return new WarehouseResponse(w.getId(), w.getOrganizationId(), w.getCode(), w.getName(), w.getCity(),
                    w.getCountry(), w.getStatus(), w.getPriority(), List.copyOf(w.getDeliveryRegions()),
                    w.getCreatedAt(), w.getUpdatedAt());
        }
    }
}
