package com.mygateapp.payments.repository;

import com.mygateapp.payments.entity.OnlinePaymentOrder;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OnlinePaymentOrderRepository extends JpaRepository<OnlinePaymentOrder, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM OnlinePaymentOrder o WHERE o.id = :id")
    Optional<OnlinePaymentOrder> findByIdForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM OnlinePaymentOrder o WHERE o.provider = :provider AND o.providerOrderId = :orderId")
    Optional<OnlinePaymentOrder> findByProviderOrderForUpdate(@Param("provider") String provider,
                                                               @Param("orderId") String providerOrderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM OnlinePaymentOrder o WHERE o.provider = :provider AND o.providerPaymentId = :paymentId")
    Optional<OnlinePaymentOrder> findByProviderPaymentForUpdate(@Param("provider") String provider,
                                                                 @Param("paymentId") String providerPaymentId);

    Optional<OnlinePaymentOrder> findByProviderAndProviderOrderId(String provider, String providerOrderId);

    Optional<OnlinePaymentOrder> findByPurposeAndTargetIdAndStatus(OnlinePaymentOrder.Purpose purpose, UUID targetId,
                                                                   OnlinePaymentOrder.Status status);

    /** Orders of the caller (as payer) or of the caller's flats, newest first. */
    @Query("""
            SELECT o FROM OnlinePaymentOrder o
            WHERE o.societyId = :societyId AND (o.userId = :userId OR o.flatId IN :flatIds)
              AND (:purpose IS NULL OR o.purpose = :purpose)
            ORDER BY o.createdAt DESC
            """)
    Page<OnlinePaymentOrder> findMine(@Param("societyId") UUID societyId, @Param("userId") UUID userId,
                                      @Param("flatIds") Collection<UUID> flatIds,
                                      @Param("purpose") OnlinePaymentOrder.Purpose purpose, Pageable pageable);

    @Query("""
            SELECT o FROM OnlinePaymentOrder o
            WHERE o.societyId = :societyId
              AND (:status IS NULL OR o.status = :status)
              AND (:settlement IS NULL OR o.settlement = :settlement)
              AND (:purpose IS NULL OR o.purpose = :purpose)
            ORDER BY o.createdAt DESC
            """)
    Page<OnlinePaymentOrder> search(@Param("societyId") UUID societyId,
                                    @Param("status") OnlinePaymentOrder.Status status,
                                    @Param("settlement") OnlinePaymentOrder.Settlement settlement,
                                    @Param("purpose") OnlinePaymentOrder.Purpose purpose, Pageable pageable);

    /**
     * Open checkouts to check with the provider, oldest first: recent ones (opened between {@code recentFrom} and
     * {@code recentTo}) on every run, older ones once more when they expire. Abandoned checkouts are not polled for
     * days; a late payment still arrives by webhook, at expiry, or when the payer refreshes.
     */
    @Query("""
            SELECT o.id FROM OnlinePaymentOrder o
            WHERE o.status = com.mygateapp.payments.entity.OnlinePaymentOrder.Status.CREATED
              AND ((o.createdAt >= :recentFrom AND o.createdAt <= :recentTo) OR o.expiresAt <= :now)
            ORDER BY o.createdAt
            """)
    List<UUID> findOpenIdsToReconcile(@Param("recentFrom") Instant recentFrom, @Param("recentTo") Instant recentTo,
                                      @Param("now") Instant now, Pageable pageable);
}
