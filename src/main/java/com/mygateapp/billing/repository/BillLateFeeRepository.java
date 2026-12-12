package com.mygateapp.billing.repository;

import com.mygateapp.billing.entity.BillLateFee;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface BillLateFeeRepository extends JpaRepository<BillLateFee, UUID> {

    /** Late fees not waived on the unsettled bills of these flats. */
    @Query("""
            SELECT COALESCE(SUM(f.amount), 0) FROM BillLateFee f
            WHERE f.societyId = :societyId AND f.bill.flat.id IN :flatIds
              AND f.status = com.mygateapp.billing.entity.BillLateFee.Status.ACTIVE
              AND f.bill.status IN (com.mygateapp.billing.entity.MaintenanceBill.Status.UNPAID,
                                    com.mygateapp.billing.entity.MaintenanceBill.Status.PARTIALLY_PAID)
            """)
    BigDecimal sumActiveOnUnsettled(@Param("societyId") UUID societyId, @Param("flatIds") Collection<UUID> flatIds);
}
