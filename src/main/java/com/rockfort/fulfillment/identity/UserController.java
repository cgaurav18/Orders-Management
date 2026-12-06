package com.rockfort.fulfillment.identity;

import com.rockfort.fulfillment.common.ApiException;
import com.rockfort.fulfillment.identity.IdentityDtos.CreateUserRequest;
import com.rockfort.fulfillment.identity.IdentityDtos.UserResponse;
import com.rockfort.fulfillment.security.CurrentUser;
import com.rockfort.fulfillment.security.Role;
import com.rockfort.fulfillment.warehouse.Warehouse;
import com.rockfort.fulfillment.warehouse.WarehouseRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@Tag(name = "Users")
@RestController
@RequestMapping("/api/v1/users")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','ORG_ADMIN')")
public class UserController {

    private final UserRepository users;
    private final OrganizationRepository organizations;
    private final WarehouseRepository warehouses;
    private final PasswordEncoder passwordEncoder;

    public UserController(UserRepository users, OrganizationRepository organizations,
                          WarehouseRepository warehouses, PasswordEncoder passwordEncoder) {
        this.users = users;
        this.organizations = organizations;
        this.warehouses = warehouses;
        this.passwordEncoder = passwordEncoder;
    }

    @Operation(summary = "Create an ORG_ADMIN or WAREHOUSE_MANAGER user",
            description = "Super admin must pass organizationId; org admins can only create users in their own organization.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public UserResponse create(@Valid @RequestBody CreateUserRequest req) {
        if (req.role() == Role.SUPER_ADMIN || req.role() == Role.API_CLIENT) {
            throw ApiException.badRequest("Role must be ORG_ADMIN or WAREHOUSE_MANAGER");
        }
        UUID orgId = CurrentUser.resolveOrg(req.organizationId());
        if (!organizations.existsById(orgId)) {
            throw ApiException.notFound("Organization");
        }
        if (users.existsByEmailIgnoreCase(req.email())) {
            throw ApiException.conflict("Email already registered");
        }

        UUID warehouseId = null;
        if (req.role() == Role.WAREHOUSE_MANAGER) {
            if (req.warehouseId() == null) {
                throw ApiException.badRequest("warehouseId is required for WAREHOUSE_MANAGER");
            }
            // the warehouse must belong to the SAME organization
            Warehouse wh = warehouses.findById(req.warehouseId())
                    .filter(w -> w.getOrganizationId().equals(orgId))
                    .orElseThrow(() -> ApiException.notFound("Warehouse"));
            warehouseId = wh.getId();
        }

        User user = new User();
        user.setEmail(req.email().trim().toLowerCase());
        user.setPasswordHash(passwordEncoder.encode(req.password()));
        user.setRole(req.role());
        user.setOrganizationId(orgId);
        user.setWarehouseId(warehouseId);
        return UserResponse.from(users.save(user));
    }

    @Operation(summary = "List users of an organization")
    @GetMapping
    public List<UserResponse> list(@RequestParam(required = false) UUID organizationId) {
        UUID orgId = CurrentUser.resolveOrg(organizationId);
        return users.findByOrganizationIdOrderByEmail(orgId).stream().map(UserResponse::from).toList();
    }
}
