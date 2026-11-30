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

    @Embeddable
    @Getter
    @Setter
    @NoArgsConstructor
    public static class Line {

        @Column(name = "label", nullable = false, length = 80)
        private String label;

        @Column(name = "amount", nullable = false, precision = 12, scale = 2)
        private BigDecimal amount;

        public Line(String label, BigDecimal amount) {
            this.label = label;
            this.amount = amount;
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

    public BigDecimal balance() {
        return total.subtract(paid);
    }

    /** Adds a saved payment and moves the bill to PARTIALLY_PAID or PAID. */
    public void addPayment(BillPayment payment) {
        payments.add(payment);
        paid = paid.add(payment.getAmount());
        status = paid.compareTo(total) >= 0 ? Status.PAID : Status.PARTIALLY_PAID;
    }
}
