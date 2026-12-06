package com.rockfort.fulfillment.security;

import java.util.UUID;

/**
 * "Who is calling" – built from a JWT or an API key on every request and stored in
 * Spring's SecurityContext. Nothing is kept in an HTTP session, so any API replica
 * can serve any request.
 *
 * @param id             user id or api-client id
 * @param name           email (user) or client name (api client), used in audit fields
 * @param organizationId null only for SUPER_ADMIN
 * @param warehouseId    only for WAREHOUSE_MANAGER
 * @param channel        only for API_CLIENT (sales channel name)
 */
public record AuthPrincipal(UUID id,
                            String name,
                            Role role,
                            UUID organizationId,
                            UUID warehouseId,
                            String channel) {

    public boolean isSuperAdmin() {
        return role == Role.SUPER_ADMIN;
    }
}
