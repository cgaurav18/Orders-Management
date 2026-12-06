package com.rockfort.fulfillment.payment;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    Optional<Payment> findByOrderId(UUID orderId);

    /**
     * SELECT ... FOR UPDATE: the payment worker and a webhook may try to settle the same payment
     * at the same moment – the row lock makes them take turns, the second sees the first's result.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.id = :id")
    Optional<Payment> lockById(@Param("id") UUID id);

    /** Compare-and-set, e.g. CONFIRMED -> REFUNDED exactly once. */
    @Modifying(flushAutomatically = true)
    @Query("update Payment p set p.status = :to, p.updatedAt = :now where p.id = :id and p.status = :from")
    int changeStatus(@Param("id") UUID id, @Param("from") Payment.Status from,
                     @Param("to") Payment.Status to, @Param("now") Instant now);

    /** Delayed-payment scheduler (step 8): payments still waiting for the provider. */
    List<Payment> findTop100ByStatusAndProviderPaymentIdIsNotNullAndUpdatedAtBefore(Payment.Status status, Instant before);
}
