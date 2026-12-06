package com.rockfort.fulfillment.catalog;

import com.rockfort.fulfillment.common.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.UUID;

/** One sellable SKU of an organization. Stock lives in {@code inventory}, per warehouse. */
@Entity
@Table(name = "products")
@Getter
@Setter
@NoArgsConstructor
public class Product extends BaseEntity {

    private UUID organizationId;
    private String sku;
    private String name;
    private BigDecimal unitPrice;
    private boolean active = true;
}
