package com.rockfort.fulfillment.warehouse;

import com.rockfort.fulfillment.common.ApiException;
import com.rockfort.fulfillment.identity.OrganizationRepository;
import com.rockfort.fulfillment.security.AuthPrincipal;
import com.rockfort.fulfillment.security.CurrentUser;
import com.rockfort.fulfillment.security.Role;
import com.rockfort.fulfillment.warehouse.WarehouseDtos.CreateWarehouseRequest;
import com.rockfort.fulfillment.warehouse.WarehouseDtos.UpdateWarehouseRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class WarehouseService {

    private final WarehouseRepository warehouses;
    private final OrganizationRepository organizations;

    public WarehouseService(WarehouseRepository warehouses, OrganizationRepository organizations) {
        this.warehouses = warehouses;
        this.organizations = organizations;
    }

    @Transactional
    public Warehouse create(CreateWarehouseRequest req) {
        UUID orgId = CurrentUser.resolveOrg(req.organizationId());
        if (!organizations.existsById(orgId)) {
            throw ApiException.notFound("Organization");
        }
        String code = req.code().toUpperCase(Locale.ROOT);
        if (warehouses.existsByOrganizationIdAndCodeIgnoreCase(orgId, code)) {
            throw ApiException.conflict("Warehouse code already exists in this organization");
        }
        Warehouse w = new Warehouse();
        w.setOrganizationId(orgId);
        w.setCode(code);
        w.setName(req.name().trim());
        w.setCity(req.city().trim());
        w.setCountry(req.country().toUpperCase(Locale.ROOT));
        if (req.priority() != null) w.setPriority(req.priority());
        w.setDeliveryRegions(normalizeRegions(req.deliveryRegions()));
        return warehouses.save(w);
    }

    /** Org users see their organization's warehouses; a warehouse manager sees only theirs. */
    @Transactional(readOnly = true)
    public List<Warehouse> list(UUID requestedOrgId) {
        AuthPrincipal p = CurrentUser.get();
        UUID orgId = CurrentUser.resolveOrg(requestedOrgId);
        if (p.role() == Role.WAREHOUSE_MANAGER) {
            return warehouses.findById(p.warehouseId()).stream().toList();
        }
        return warehouses.findByOrganizationIdOrderByPriorityAscCodeAsc(orgId);
    }

    @Transactional(readOnly = true)
    public Warehouse get(UUID id) {
        return loadAccessible(id);
    }

    @Transactional
    public Warehouse update(UUID id, UpdateWarehouseRequest req) {
        Warehouse w = loadAccessible(id);
        w.setName(req.name().trim());
        w.setCity(req.city().trim());
        w.setPriority(req.priority());
        w.setDeliveryRegions(normalizeRegions(req.deliveryRegions()));
        return w; // dirty checking writes the change on commit; @Version guards concurrent edits
    }

    /** Only ACTIVE warehouses take part in allocation (step 6). */
    @Transactional
    public Warehouse changeStatus(UUID id, Warehouse.Status status) {
        Warehouse w = loadAccessible(id);
        w.setStatus(status);
        return w;
    }

    /** Loads a warehouse the caller may access, else 404 (incl. other org / other manager's warehouse). */
    public Warehouse loadAccessible(UUID id) {
        return warehouses.findById(id)
                .filter(w -> CurrentUser.canAccessWarehouse(w.getOrganizationId(), w.getId()))
                .orElseThrow(() -> ApiException.notFound("Warehouse"));
    }

    private static List<String> normalizeRegions(List<String> regions) {
        return new ArrayList<>(regions.stream().map(r -> r.trim().toUpperCase(Locale.ROOT)).distinct().toList());
    }
}
