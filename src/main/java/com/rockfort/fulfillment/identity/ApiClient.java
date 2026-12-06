package com.rockfort.fulfillment.identity;

import com.rockfort.fulfillment.common.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/**
 * A sales channel (web store, marketplace, POS ...) that pushes orders with an API key.
 * Only the SHA-256 hash of the key is stored.
 */
@Entity
@Table(name = "api_clients")
@Getter
@Setter
@NoArgsConstructor
public class ApiClient extends BaseEntity {

    private UUID organizationId;

    private String name;

    /** e.g. WEB_STORE, MARKETPLACE, POS – copied onto every order this client creates. */
    private String channel;

    private String keyPrefix;

    private String keyHash;

    private boolean enabled = true;
}
