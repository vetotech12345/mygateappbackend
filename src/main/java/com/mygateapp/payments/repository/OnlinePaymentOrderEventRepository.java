package com.mygateapp.payments.repository;

import com.mygateapp.payments.entity.OnlinePaymentOrderEvent;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OnlinePaymentOrderEventRepository extends JpaRepository<OnlinePaymentOrderEvent, UUID> {

    List<OnlinePaymentOrderEvent> findByOrderIdOrderByOccurredAtAsc(UUID orderId);
}
