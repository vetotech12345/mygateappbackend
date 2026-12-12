package com.mygateapp.billing.entity;

import com.mygateapp.common.VersionedEntity;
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
import java.time.LocalDate;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/**
 * A late fee the billing job charged to an overdue bill (V23). The bill carries it as a LATE_FEE line. A waiver keeps
 * the row (WAIVED, who, when, why) and takes the line off the bill.
 */
@Entity
@Table(name = "maintenance_bill_late_fees")
@Getter
@Setter
public class BillLateFee extends VersionedEntity {

    public enum Status { ACTIVE, WAIVED }

    @Column(name = "society_id", nullable = false, updatable = false)
    private UUID societyId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "bill_id", nullable = false, updatable = false)
    private MaintenanceBill bill;

    /** Month of lateness: 1 for the first charge, 2 for the one a month later (monthly policies), ... */
    @Column(name = "charge_no", nullable = false, updatable = false)
    private int chargeNo;

    @Column(name = "charged_on", nullable = false, updatable = false)
    private LocalDate chargedOn;

    @Column(name = "amount", nullable = false, updatable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    /** Percentage policies: the rate and the unpaid charges it was applied to. NULL for a flat fee. */
    @Column(name = "percent", updatable = false, precision = 5, scale = 2)
    private BigDecimal percent;

    @Column(name = "base_amount", updatable = false, precision = 12, scale = 2)
    private BigDecimal baseAmount;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 10)
    private Status status = Status.ACTIVE;

    @Column(name = "waived_by")
    private UUID waivedBy;

    @Column(name = "waived_at")
    private Instant waivedAt;

    @Column(name = "waive_note", length = 200)
    private String waiveNote;
}
