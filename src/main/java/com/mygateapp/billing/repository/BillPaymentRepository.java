package com.mygateapp.billing.repository;

import com.mygateapp.billing.entity.BillPayment;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BillPaymentRepository extends JpaRepository<BillPayment, UUID> {
}
