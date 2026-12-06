package com.rockfort.fulfillment.security;

import com.rockfort.fulfillment.common.ApiException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.UUID;

/**
 * Organization isolation helpers – used by every service.
 * <p>
 * Rule of thumb:
 * <ul>
 *   <li>WRITE / LIST: the organization comes from the caller's token ({@link #resolveOrg}),
 *       never trusted from the request body.</li>
 *   <li>READ BY ID: load the row, then {@link #canAccessOrg} – if it belongs to another
 *       organization we answer 404 (not 403) so callers cannot even probe that it exists.</li>
 * </ul>
 */
public final class CurrentUser {

    private CurrentUser() {
    }

    public static AuthPrincipal get() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof AuthPrincipal p)) {
            throw ApiException.unauthorized("Authentication required");
        }
        return p;
    }

    /**
     * The organization a request operates on. Org-bound callers are pinned to their own
     * organization; only the super admin may (and must) choose one explicitly.
     */
    public static UUID resolveOrg(UUID requestedOrgId) {
        AuthPrincipal p = get();
        if (p.isSuperAdmin()) {
            if (requestedOrgId == null) {
                throw ApiException.badRequest("organizationId is required for SUPER_ADMIN");
            }
            return requestedOrgId;
        }
        if (requestedOrgId != null && !requestedOrgId.equals(p.organizationId())) {
            throw ApiException.forbidden("You cannot act on another organization");
        }
        return p.organizationId();
    }

    /** True if the caller may see data of the given organization. */
    public static boolean canAccessOrg(UUID organizationId) {
        AuthPrincipal p = get();
        return p.isSuperAdmin() || (organizationId != null && organizationId.equals(p.organizationId()));
    }

    /** Warehouse managers are further restricted to their own warehouse. */
    public static boolean canAccessWarehouse(UUID organizationId, UUID warehouseId) {
        AuthPrincipal p = get();
        if (!canAccessOrg(organizationId)) return false;
        return p.role() != Role.WAREHOUSE_MANAGER || warehouseId.equals(p.warehouseId());
    }
}
