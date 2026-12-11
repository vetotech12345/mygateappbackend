package com.mygateapp.payments.entity;

import com.mygateapp.common.IdentifiedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/** Immutable history of an online payment order. */
@Entity
@Table(name = "online_payment_order_events")
@Getter
@Setter
public class OnlinePaymentOrderEvent extends IdentifiedEntity {

    public enum Source { APP, CHECKOUT, WEBHOOK, RECONCILIATION, OFFICE, SYSTEM }

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Column(name = "society_id", nullable = false, updatable = false)
    private UUID societyId;

    @Column(name = "status", nullable = false, updatable = false, length = 20)
    private String status;

    @Column(name = "source", nullable = false, updatable = false, length = 20)
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    private Source source;

    @Column(name = "detail", updatable = false, length = 300)
    private String detail;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;
}
