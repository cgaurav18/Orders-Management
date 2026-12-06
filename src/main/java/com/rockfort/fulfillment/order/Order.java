package com.rockfort.fulfillment.order;

import com.rockfort.fulfillment.common.BaseEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Entity name is "CustomerOrder" because ORDER is a reserved word in JPQL/SQL.
 * Status is only changed through {@link OrderLifecycle}, which enforces the state machine.
 */
@Entity(name = "CustomerOrder")
@Table(name = "orders")
@Getter
@Setter
@NoArgsConstructor
public class Order extends BaseEntity {

    private UUID organizationId;
    private UUID apiClientId;
    private String channel;
    private String externalOrderRef;
    private String idempotencyKey;
    private String requestHash;

    @Enumerated(EnumType.STRING)
    @Setter(AccessLevel.PACKAGE) // only OrderLifecycle (same package) may change it
    private OrderStatus status = OrderStatus.PENDING; // every new order starts here

    private String customerName;
    private String customerEmail;
    private String shippingAddress;
    private String shippingRegion;
    private BigDecimal totalAmount;
    private String currency;
    private UUID correlationId;
    private String failureReason;

    /**
     * Optimistic locking: if two workers load the same order and both try to change it,
     * the second UPDATE finds a different version and fails instead of overwriting.
     */
    @Version
    private long version;

    private Instant updatedAt = Instant.now();

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<OrderItem> items = new ArrayList<>();

    public void addItem(OrderItem item) {
        item.setOrder(this);
        items.add(item);
    }

    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }
}
