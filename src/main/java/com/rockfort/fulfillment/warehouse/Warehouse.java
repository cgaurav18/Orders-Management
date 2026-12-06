package com.rockfort.fulfillment.warehouse;

import com.rockfort.fulfillment.common.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "warehouses")
@Getter
@Setter
@NoArgsConstructor
public class Warehouse extends BaseEntity {

    public enum Status { ACTIVE, INACTIVE, MAINTENANCE }

    private UUID organizationId;
    private String code;
    private String name;
    private String city;
    private String country;

    @Enumerated(EnumType.STRING)
    private Status status = Status.ACTIVE;

    /** Lower = preferred by the allocation engine. */
    private int priority = 100;

    /** Region codes this warehouse delivers to (Postgres TEXT[]). */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(columnDefinition = "text[]")
    private List<String> deliveryRegions = new ArrayList<>();

    /** Optimistic locking: concurrent edits fail instead of silently overwriting. */
    @Version
    private long version;

    private Instant updatedAt = Instant.now();

    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }
}
