package com.mygateapp.billing.repository;

import com.mygateapp.billing.entity.BillPayment;
import java.time.Instant;
import java.util.Collection;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface BillPaymentRepository extends JpaRepository<BillPayment, UUID> {

    /** Payment history, newest first ({@code restrict}: only these flats; {@code anyMethod}: ignore {@code method}). */
    @Query(value = """
            SELECT p FROM BillPayment p JOIN FETCH p.bill b
            WHERE p.societyId = :societyId AND (:restrict = false OR b.flat.id IN :flatIds)
              AND p.paidAt >= :from AND p.paidAt < :to AND (:anyMethod = true OR p.method = :method)
            ORDER BY p.paidAt DESC, p.id DESC
            """, countQuery = """
            SELECT COUNT(p) FROM BillPayment p JOIN p.bill b
            WHERE p.societyId = :societyId AND (:restrict = false OR b.flat.id IN :flatIds)
              AND p.paidAt >= :from AND p.paidAt < :to AND (:anyMethod = true OR p.method = :method)
            """)
    Page<BillPayment> history(@Param("societyId") UUID societyId, @Param("restrict") boolean restrict,
                              @Param("flatIds") Collection<UUID> flatIds, @Param("from") Instant from,
                              @Param("to") Instant to, @Param("anyMethod") boolean anyMethod,
                              @Param("method") BillPayment.Method method, Pageable pageable);
}
