package com.mygateapp.billing.repository;

import com.mygateapp.billing.entity.MaintenanceBill;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MaintenanceBillRepository extends JpaRepository<MaintenanceBill, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM MaintenanceBill b WHERE b.id = :id")
    Optional<MaintenanceBill> findByIdForUpdate(@Param("id") UUID id);

    boolean existsByFlatIdAndPeriod(UUID flatId, LocalDate period);

    /** Not settled (UNPAID / PARTIALLY_PAID), oldest due date first. */
    @Query(value = """
            SELECT b FROM MaintenanceBill b
            WHERE b.societyId = :societyId AND (:restrict = false OR b.flat.id IN :flatIds)
              AND b.status IN (com.mygateapp.billing.entity.MaintenanceBill.Status.UNPAID,
                               com.mygateapp.billing.entity.MaintenanceBill.Status.PARTIALLY_PAID)
            ORDER BY b.dueDate ASC, b.period ASC, b.billNumber ASC
            """, countQuery = """
            SELECT COUNT(b) FROM MaintenanceBill b
            WHERE b.societyId = :societyId AND (:restrict = false OR b.flat.id IN :flatIds)
              AND b.status IN (com.mygateapp.billing.entity.MaintenanceBill.Status.UNPAID,
                               com.mygateapp.billing.entity.MaintenanceBill.Status.PARTIALLY_PAID)
            """)
    Page<MaintenanceBill> findDue(@Param("societyId") UUID societyId, @Param("restrict") boolean restrict,
                                  @Param("flatIds") Collection<UUID> flatIds, Pageable pageable);

    /** PAID or WAIVED, newest period first. */
    @Query(value = """
            SELECT b FROM MaintenanceBill b
            WHERE b.societyId = :societyId AND (:restrict = false OR b.flat.id IN :flatIds)
              AND b.status IN (com.mygateapp.billing.entity.MaintenanceBill.Status.PAID,
                               com.mygateapp.billing.entity.MaintenanceBill.Status.WAIVED)
            ORDER BY b.period DESC, b.billNumber ASC
            """, countQuery = """
            SELECT COUNT(b) FROM MaintenanceBill b
            WHERE b.societyId = :societyId AND (:restrict = false OR b.flat.id IN :flatIds)
              AND b.status IN (com.mygateapp.billing.entity.MaintenanceBill.Status.PAID,
                               com.mygateapp.billing.entity.MaintenanceBill.Status.WAIVED)
            """)
    Page<MaintenanceBill> findSettled(@Param("societyId") UUID societyId, @Param("restrict") boolean restrict,
                                      @Param("flatIds") Collection<UUID> flatIds, Pageable pageable);

    @Query("""
            SELECT COALESCE(SUM(b.total - b.paid), 0) FROM MaintenanceBill b
            WHERE b.societyId = :societyId AND b.flat.id IN :flatIds
              AND b.status IN (com.mygateapp.billing.entity.MaintenanceBill.Status.UNPAID,
                               com.mygateapp.billing.entity.MaintenanceBill.Status.PARTIALLY_PAID)
            """)
    BigDecimal sumOutstanding(@Param("societyId") UUID societyId, @Param("flatIds") Collection<UUID> flatIds);

    /** Unsettled bills whose due date has ended ({@code dueDate < today}). */
    @Query("""
            SELECT COUNT(b) FROM MaintenanceBill b
            WHERE b.societyId = :societyId AND b.flat.id IN :flatIds AND b.dueDate < :today
              AND b.status IN (com.mygateapp.billing.entity.MaintenanceBill.Status.UNPAID,
                               com.mygateapp.billing.entity.MaintenanceBill.Status.PARTIALLY_PAID)
            """)
    long countOverdue(@Param("societyId") UUID societyId, @Param("flatIds") Collection<UUID> flatIds,
                      @Param("today") LocalDate today);

    /** What is left of the unsettled bills whose due date has ended ({@code dueDate < today}). */
    @Query("""
            SELECT COALESCE(SUM(b.total - b.paid), 0) FROM MaintenanceBill b
            WHERE b.societyId = :societyId AND b.flat.id IN :flatIds AND b.dueDate < :today
              AND b.status IN (com.mygateapp.billing.entity.MaintenanceBill.Status.UNPAID,
                               com.mygateapp.billing.entity.MaintenanceBill.Status.PARTIALLY_PAID)
            """)
    BigDecimal sumOverdue(@Param("societyId") UUID societyId, @Param("flatIds") Collection<UUID> flatIds,
                          @Param("today") LocalDate today);

    /** Earliest due date of the unsettled bills that are not overdue yet. */
    @Query("""
            SELECT MIN(b.dueDate) FROM MaintenanceBill b
            WHERE b.societyId = :societyId AND b.flat.id IN :flatIds AND b.dueDate >= :today
              AND b.status IN (com.mygateapp.billing.entity.MaintenanceBill.Status.UNPAID,
                               com.mygateapp.billing.entity.MaintenanceBill.Status.PARTIALLY_PAID)
            """)
    LocalDate nextDueDate(@Param("societyId") UUID societyId, @Param("flatIds") Collection<UUID> flatIds,
                          @Param("today") LocalDate today);
}
