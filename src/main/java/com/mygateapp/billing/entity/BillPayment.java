package com.mygateapp.billing.entity;

import com.mygateapp.common.IdentifiedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/** A payment recorded against a maintenance bill. Immutable once written (database trigger). */
@Entity
@Table(name = "maintenance_bill_payments")
@Getter
@Setter
public class BillPayment extends IdentifiedEntity {

    /** Codes match the Flutter {@code BillPaymentMethod} enum. */
    public enum Method { UPI, CASH, CHEQUE, BANK_TRANSFER, ONLINE }

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "bill_id", nullable = false, updatable = false)
    private MaintenanceBill bill;

    @Column(name = "society_id", nullable = false, updatable = false)
    private UUID societyId;

    @Column(name = "amount", nullable = false, updatable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(name = "paid_at", nullable = false, updatable = false)
    private Instant paidAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "method", nullable = false, updatable = false, length = 20)
    private Method method;

    @Column(name = "reference", updatable = false, length = 60)
    private String reference;

    @Column(name = "recorded_by", updatable = false)
    private UUID recordedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
