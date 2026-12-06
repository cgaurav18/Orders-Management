package com.rockfort.fulfillment.shipping;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ShipmentRepository extends JpaRepository<Shipment, UUID> {

    List<Shipment> findByOrderId(UUID orderId);

    Optional<Shipment> findByOrderIdAndWarehouseId(UUID orderId, UUID warehouseId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Shipment s where s.id = :id")
    Optional<Shipment> lockById(@Param("id") UUID id);

    /** Shipment status-check scheduler (step 8): parcels with no news for a while. */
    List<Shipment> findTop100ByStatusInAndProviderShipmentIdIsNotNullAndUpdatedAtBefore(
            Collection<Shipment.Status> statuses, Instant before);

    @Query("""
            select new com.rockfort.fulfillment.order.OrderDtos$ShipmentView(
                     s.id, w.code, s.status, s.provider, s.providerShipmentId, s.trackingNumber, s.lastError)
              from Shipment s, Warehouse w
             where w.id = s.warehouseId and s.orderId = :orderId
             order by w.code
            """)
    List<com.rockfort.fulfillment.order.OrderDtos.ShipmentView> describe(@Param("orderId") UUID orderId);
}
