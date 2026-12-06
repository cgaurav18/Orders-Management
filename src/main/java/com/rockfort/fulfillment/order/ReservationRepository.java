package com.rockfort.fulfillment.order;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface ReservationRepository extends JpaRepository<Reservation, UUID> {

    List<Reservation> findByOrderIdAndStatus(UUID orderId, Reservation.Status status);

    /**
     * Compare-and-set on the reservation status: only ONE caller can move a given reservation
     * from RESERVED to RELEASED/SHIPPED (returns 1), any concurrent or repeated call gets 0.
     * This is what makes release/ship idempotent – stock is never returned twice.
     */
    @Modifying(flushAutomatically = true)
    @Query("""
            update Reservation r set r.status = :to, r.updatedAt = :now
             where r.id = :id and r.status = :from
            """)
    int changeStatus(@Param("id") UUID id,
                     @Param("from") Reservation.Status from,
                     @Param("to") Reservation.Status to,
                     @Param("now") Instant now);

    @Query("""
            select new com.rockfort.fulfillment.order.OrderDtos$ReservationResponse(
                     r.warehouseId, w.code, p.sku, r.quantity, r.status, r.expiresAt)
              from Reservation r, Warehouse w, Product p
             where w.id = r.warehouseId and p.id = r.productId and r.orderId = :orderId
             order by w.code, p.sku
            """)
    List<OrderDtos.ReservationResponse> describe(@Param("orderId") UUID orderId);
}
