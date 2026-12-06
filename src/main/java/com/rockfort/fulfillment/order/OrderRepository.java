package com.rockfort.fulfillment.order;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<Order, UUID> {

    Optional<Order> findByOrganizationIdAndIdempotencyKey(UUID organizationId, String idempotencyKey);

    boolean existsByOrganizationIdAndChannelAndExternalOrderRef(UUID organizationId, String channel, String externalOrderRef);

    @Query("""
            select o from CustomerOrder o
             where o.organizationId = :orgId
               and (:status is null or o.status = :status)
               and (:channel is null or o.channel = :channel)
               and (:apiClientId is null or o.apiClientId = :apiClientId)
            """)
    Page<Order> search(@Param("orgId") UUID orgId,
                       @Param("status") OrderStatus status,
                       @Param("channel") String channel,
                       @Param("apiClientId") UUID apiClientId,
                       Pageable pageable);
}
