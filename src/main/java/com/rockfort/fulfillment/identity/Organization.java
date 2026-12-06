package com.rockfort.fulfillment.identity;

import com.rockfort.fulfillment.common.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A tenant. Also holds the tenant's configurable fulfillment rules. */
@Entity
@Table(name = "organizations")
@Getter
@Setter
@NoArgsConstructor
public class Organization extends BaseEntity {

    private String name;

    /** May one order be shipped from several warehouses? */
    private boolean allowSplitShipments = true;

    /** Upper bound of warehouses one order may be split across. */
    private int maxSplitWarehouses = 3;

    /** How long reserved stock waits for payment before it is released. */
    private int reservationTtlMinutes = 30;
}
