package com.mygateapp.billing.entity;

import com.mygateapp.common.VersionedEntity;
import com.mygateapp.flats.entity.Flat;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A flat's maintenance bill for one month. The society office issues it (UNPAID) and records payments against it
 * (PARTIALLY_PAID, then PAID) or waives it (WAIVED). "Overdue" is not a status: the app works it out from
 * {@code dueDate}.
 */
@Entity
@Table(name = "maintenance_bills")
@Getter
@Setter
public class MaintenanceBill extends VersionedEntity {

    /** Codes match the Flutter {@code BillStatus} enum. */
    public enum Status {
        UNPAID, PARTIALLY_PAID, PAID, WAIVED;

        public boolean settled() {
            return this == PAID || this == WAIVED;
        }
    }

    /** CHARGE: issued by the office. LATE_FEE: added by the late fee job (V23), after the charges. */
    public enum LineKind { CHARGE, LATE_FEE }

    @Embeddable
    @Getter
    @Setter
    @NoArgsConstructor
    public static class Line {

        @Column(name = "label", nullable = false, length = 80)
        private String label;

        @Column(name = "amount", nullable = false, precision = 12, scale = 2)
        private BigDecimal amount;

        @Enumerated(EnumType.STRING)
        @Column(name = "kind", nullable = false, length = 10)
        private LineKind kind = LineKind.CHARGE;

        /** The late fee this line charges (kind LATE_FEE only). */
        @Column(name = "late_fee_id")
        private UUID lateFeeId;

        public Line(String label, BigDecimal amount) {
            this.label = label;
            this.amount = amount;
        }

        public static Line lateFee(String label, BigDecimal amount, UUID lateFeeId) {
            Line line = new Line(label, amount);
            line.kind = LineKind.LATE_FEE;
            line.lateFeeId = lateFeeId;
            return line;
        }
    }

    @Column(name = "society_id", nullable = false)
    private UUID societyId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "flat_id", nullable = false)
    private Flat flat;

    @Column(name = "bill_number", nullable = false, length = 60)
    private String billNumber;

    /** First day of the billing month. */
    @Column(name = "period", nullable = false)
    private LocalDate period;

    @Column(name = "issued_at", nullable = false)
    private Instant issuedAt;

    @Column(name = "due_date", nullable = false)
    private LocalDate dueDate;

    @ElementCollection
    @CollectionTable(name = "maintenance_bill_lines", joinColumns = @JoinColumn(name = "bill_id"))
    @OrderColumn(name = "position")
    private List<Line> lines = new ArrayList<>();

    @Column(name = "total", nullable = false, precision = 12, scale = 2)
    private BigDecimal total;

    @Column(name = "paid", nullable = false, precision = 12, scale = 2)
    private BigDecimal paid = BigDecimal.ZERO;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency = "INR";

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status;

    @Column(name = "note", length = 200)
    private String note;

    @Column(name = "created_by")
    private UUID createdBy;

    /** Saved through {@code BillPaymentRepository}; never changed once written. */
    @OneToMany(mappedBy = "bill")
    @OrderBy("paidAt ASC")
    private List<BillPayment> payments = new ArrayList<>();

    /** Late fees charged to the bill (V23), waived ones included. Saved through {@code BillLateFeeRepository}. */
    @OneToMany(mappedBy = "bill")
    @OrderBy("chargeNo ASC")
    private List<BillLateFee> lateFees = new ArrayList<>();

    public BigDecimal balance() {
        return total.subtract(paid);
    }

    /** What the office charged, late fees excluded. */
    public BigDecimal chargesTotal() {
        return lines.stream().filter(l -> l.getKind() == LineKind.CHARGE).map(Line::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** The part of the charges not paid yet (payments count towards the charges before late fees). */
    public BigDecimal unpaidCharges() {
        return chargesTotal().subtract(paid).max(BigDecimal.ZERO);
    }

    /** Adds a saved payment and moves the bill to PARTIALLY_PAID or PAID. */
    public void addPayment(BillPayment payment) {
        payments.add(payment);
        paid = paid.add(payment.getAmount());
        status = paid.compareTo(total) >= 0 ? Status.PAID : Status.PARTIALLY_PAID;
    }

    /** Adds a saved late fee: a LATE_FEE line, and the total grows (an unsettled bill stays unsettled). */
    public void addLateFee(BillLateFee fee, String label) {
        lateFees.add(fee);
        lines.add(Line.lateFee(label, fee.getAmount(), fee.getId()));
        total = total.add(fee.getAmount());
    }

    /** Takes a waived late fee off the bill: its line goes, the total shrinks, and the bill may now be paid. */
    public void removeLateFee(BillLateFee fee) {
        lines.removeIf(l -> l.getKind() == LineKind.LATE_FEE && java.util.Objects.equals(l.getLateFeeId(), fee.getId()));
        total = total.subtract(fee.getAmount());
        if (status != Status.WAIVED) {
            status = paid.compareTo(total) >= 0 ? Status.PAID : paid.signum() > 0 ? Status.PARTIALLY_PAID : Status.UNPAID;
        }
    }
}
