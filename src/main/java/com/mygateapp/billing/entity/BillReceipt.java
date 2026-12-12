package com.mygateapp.billing.entity;

import com.mygateapp.common.IdentifiedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/**
 * The receipt of a maintenance bill payment (V23): what was paid, written once when the payment was recorded, so a
 * later rename of the society or the flat does not rewrite it. Immutable (database trigger).
 */
@Entity
@Table(name = "maintenance_bill_receipts")
@Getter
@Setter
public class BillReceipt extends IdentifiedEntity {

    @Column(name = "society_id", nullable = false, updatable = false)
    private UUID societyId;

    @Column(name = "payment_id", nullable = false, updatable = false)
    private UUID paymentId;

    @Column(name = "bill_id", nullable = false, updatable = false)
    private UUID billId;

    @Column(name = "flat_id", nullable = false, updatable = false)
    private UUID flatId;

    @Column(name = "receipt_number", nullable = false, updatable = false, length = 40)
    private String receiptNumber;

    @Column(name = "issued_at", nullable = false, updatable = false)
    private Instant issuedAt;

    @Column(name = "society_name", nullable = false, updatable = false, length = 120)
    private String societyName;

    @Column(name = "society_address", nullable = false, updatable = false, length = 400)
    private String societyAddress;

    @Column(name = "flat_label", nullable = false, updatable = false, length = 80)
    private String flatLabel;

    /** Who paid online; NULL when the office recorded the payment (the receipt is made out to the flat). */
    @Column(name = "payer_name", updatable = false, length = 80)
    private String payerName;

    @Column(name = "bill_number", nullable = false, updatable = false, length = 60)
    private String billNumber;

    @Column(name = "bill_period", nullable = false, updatable = false)
    private LocalDate billPeriod;

    @Column(name = "amount", nullable = false, updatable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(name = "method", nullable = false, updatable = false, length = 20)
    private BillPayment.Method method;

    @Column(name = "reference", updatable = false, length = 60)
    private String reference;

    @Column(name = "paid_at", nullable = false, updatable = false)
    private Instant paidAt;

    /** The bill right after this payment. */
    @Column(name = "bill_total", nullable = false, updatable = false, precision = 12, scale = 2)
    private BigDecimal billTotal;

    @Column(name = "balance_after", nullable = false, updatable = false, precision = 12, scale = 2)
    private BigDecimal balanceAfter;

    /** The office user who recorded it; NULL for online payments. */
    @Column(name = "received_by_name", updatable = false, length = 80)
    private String receivedByName;
}
