package com.rockfort.fulfillment.identity;

import com.rockfort.fulfillment.common.BaseEntity;
import com.rockfort.fulfillment.security.Role;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/** A human who logs in with email + password and receives a JWT. */
@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
public class User extends BaseEntity {

    /** null only for SUPER_ADMIN. */
    private UUID organizationId;

    private String email;

    private String passwordHash;

    @Enumerated(EnumType.STRING)
    private Role role;

    /** Set only for WAREHOUSE_MANAGER. */
    private UUID warehouseId;

    private boolean enabled = true;
}
