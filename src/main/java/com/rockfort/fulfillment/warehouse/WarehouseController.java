package com.rockfort.fulfillment.warehouse;

import com.rockfort.fulfillment.warehouse.WarehouseDtos.CreateWarehouseRequest;
import com.rockfort.fulfillment.warehouse.WarehouseDtos.StatusRequest;
import com.rockfort.fulfillment.warehouse.WarehouseDtos.UpdateWarehouseRequest;
import com.rockfort.fulfillment.warehouse.WarehouseDtos.WarehouseResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@Tag(name = "Warehouses")
@RestController
@RequestMapping("/api/v1/warehouses")
public class WarehouseController {

    private final WarehouseService service;

    public WarehouseController(WarehouseService service) {
        this.service = service;
    }

    @Operation(summary = "Create a warehouse")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ORG_ADMIN')")
    public WarehouseResponse create(@Valid @RequestBody CreateWarehouseRequest req) {
        return WarehouseResponse.from(service.create(req));
    }

    @Operation(summary = "List warehouses (warehouse managers see only their own)")
    @GetMapping
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ORG_ADMIN','WAREHOUSE_MANAGER')")
    public List<WarehouseResponse> list(@RequestParam(required = false) UUID organizationId) {
        return service.list(organizationId).stream().map(WarehouseResponse::from).toList();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ORG_ADMIN','WAREHOUSE_MANAGER')")
    public WarehouseResponse get(@PathVariable UUID id) {
        return WarehouseResponse.from(service.get(id));
    }

    @Operation(summary = "Update name, city, priority and delivery regions")
    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ORG_ADMIN')")
    public WarehouseResponse update(@PathVariable UUID id, @Valid @RequestBody UpdateWarehouseRequest req) {
        return WarehouseResponse.from(service.update(id, req));
    }

    @Operation(summary = "Change operational status (ACTIVE / INACTIVE / MAINTENANCE)")
    @PatchMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ORG_ADMIN','WAREHOUSE_MANAGER')")
    public WarehouseResponse changeStatus(@PathVariable UUID id, @Valid @RequestBody StatusRequest req) {
        return WarehouseResponse.from(service.changeStatus(id, req.status()));
    }
}
