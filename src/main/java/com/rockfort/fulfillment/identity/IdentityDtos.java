package com.rockfort.fulfillment.identity;

import com.rockfort.fulfillment.security.AuthPrincipal;
import com.rockfort.fulfillment.security.Role;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

/** Request / response bodies of the identity endpoints. Entities are never exposed directly. */
public final class IdentityDtos {

    private IdentityDtos() {
    }

    // ---------------------------------------------------------------- auth
    public record LoginRequest(@NotBlank @Email String email,
                               @NotBlank String password) {
    }

    public record TokenResponse(String accessToken, String tokenType, long expiresInSeconds, Role role) {
    }

    public record MeResponse(UUID id, String name, Role role, UUID organizationId, UUID warehouseId, String channel) {
        static MeResponse from(AuthPrincipal p) {
            return new MeResponse(p.id(), p.name(), p.role(), p.organizationId(), p.warehouseId(), p.channel());
        }
    }

    // ---------------------------------------------------------------- organizations
    public record CreateOrganizationRequest(@NotBlank @Size(max = 200) String name,
                                            Boolean allowSplitShipments,
                                            @Min(1) @Max(10) Integer maxSplitWarehouses,
                                            @Min(1) @Max(1440) Integer reservationTtlMinutes) {
    }

    public record FulfillmentRulesRequest(@NotNull Boolean allowSplitShipments,
                                          @NotNull @Min(1) @Max(10) Integer maxSplitWarehouses,
                                          @NotNull @Min(1) @Max(1440) Integer reservationTtlMinutes) {
    }

    public record OrganizationResponse(UUID id, String name, boolean allowSplitShipments,
                                       int maxSplitWarehouses, int reservationTtlMinutes, Instant createdAt) {
        static OrganizationResponse from(Organization o) {
            return new OrganizationResponse(o.getId(), o.getName(), o.isAllowSplitShipments(),
                    o.getMaxSplitWarehouses(), o.getReservationTtlMinutes(), o.getCreatedAt());
        }
    }

    // ---------------------------------------------------------------- users
    public record CreateUserRequest(@NotBlank @Email @Size(max = 255) String email,
                                    @NotBlank @Size(min = 10, max = 100) String password,
                                    @NotNull Role role,
                                    UUID organizationId,
                                    UUID warehouseId) {
    }

    public record UserResponse(UUID id, String email, Role role, UUID organizationId, UUID warehouseId,
                               boolean enabled, Instant createdAt) {
        static UserResponse from(User u) {
            return new UserResponse(u.getId(), u.getEmail(), u.getRole(), u.getOrganizationId(),
                    u.getWarehouseId(), u.isEnabled(), u.getCreatedAt());
        }
    }

    // ---------------------------------------------------------------- api clients
    public record CreateApiClientRequest(@NotBlank @Size(max = 200) String name,
                                         @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]{1,49}$",
                                                 message = "must be UPPER_SNAKE_CASE, e.g. WEB_STORE")
                                         String channel,
                                         UUID organizationId) {
    }

    public record ApiClientResponse(UUID id, String name, String channel, String keyPrefix,
                                    boolean enabled, Instant createdAt) {
        static ApiClientResponse from(ApiClient c) {
            return new ApiClientResponse(c.getId(), c.getName(), c.getChannel(), c.getKeyPrefix(),
                    c.isEnabled(), c.getCreatedAt());
        }
    }

    /** The only time the plain-text key is ever shown. */
    public record ApiClientCreatedResponse(ApiClientResponse client, String apiKey) {
    }
}
