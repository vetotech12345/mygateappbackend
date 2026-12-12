package com.mygateapp.billing.repository;

import com.mygateapp.billing.entity.BillReceipt;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BillReceiptRepository extends JpaRepository<BillReceipt, UUID> {

    List<BillReceipt> findByPaymentIdIn(Collection<UUID> paymentIds);
}
