package com.rockfort.fulfillment.identity;

import com.rockfort.fulfillment.common.ApiException;
import com.rockfort.fulfillment.identity.IdentityDtos.CreateOrganizationRequest;
import com.rockfort.fulfillment.identity.IdentityDtos.FulfillmentRulesRequest;
import com.rockfort.fulfillment.identity.IdentityDtos.OrganizationResponse;
import com.rockfort.fulfillment.security.AuthPrincipal;
import com.rockfort.fulfillment.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@Tag(name = "Organizations")
@RestController
@RequestMapping("/api/v1/organizations")
public class OrganizationController {

    private final OrganizationRepository organizations;

    public OrganizationController(OrganizationRepository organizations) {
        this.organizations = organizations;
    }

    @Operation(summary = "Create an organization (tenant)")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Transactional
    public OrganizationResponse create(@Valid @RequestBody CreateOrganizationRequest req) {
        if (organizations.existsByNameIgnoreCase(req.name())) {
            throw ApiException.conflict("Organization name already exists");
        }
        Organization org = new Organization();
        org.setName(req.name().trim());
        if (req.allowSplitShipments() != null) org.setAllowSplitShipments(req.allowSplitShipments());
        if (req.maxSplitWarehouses() != null) org.setMaxSplitWarehouses(req.maxSplitWarehouses());
        if (req.reservationTtlMinutes() != null) org.setReservationTtlMinutes(req.reservationTtlMinutes());
        return OrganizationResponse.from(organizations.save(org));
    }

    @Operation(summary = "List organizations (super admin: all, everyone else: their own)")
    @GetMapping
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ORG_ADMIN','WAREHOUSE_MANAGER')")
    public List<OrganizationResponse> list() {
        AuthPrincipal p = CurrentUser.get();
        List<Organization> result = p.isSuperAdmin()
                ? organizations.findAll()
                : organizations.findById(p.organizationId()).stream().toList();
        return result.stream().map(OrganizationResponse::from).toList();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ORG_ADMIN','WAREHOUSE_MANAGER')")
    public OrganizationResponse get(@PathVariable UUID id) {
        return OrganizationResponse.from(load(id));
    }

    @Operation(summary = "Change the fulfillment rules used by the allocation engine")
    @PutMapping("/{id}/fulfillment-rules")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ORG_ADMIN')")
    @Transactional
    public OrganizationResponse updateRules(@PathVariable UUID id, @Valid @RequestBody FulfillmentRulesRequest req) {
        Organization org = load(id);
        org.setAllowSplitShipments(req.allowSplitShipments());
        org.setMaxSplitWarehouses(req.maxSplitWarehouses());
        org.setReservationTtlMinutes(req.reservationTtlMinutes());
        return OrganizationResponse.from(org);
    }

    private Organization load(UUID id) {
        return organizations.findById(id)
                .filter(o -> CurrentUser.canAccessOrg(o.getId()))
                .orElseThrow(() -> ApiException.notFound("Organization"));
    }
}
