package com.mygateapp.payments.entity;

import com.mygateapp.common.VersionedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/** One checkout for one bill or pending parking payment (see V17). */
@Entity
@Table(name = "online_payment_orders")
@Getter
@Setter
public class OnlinePaymentOrder extends VersionedEntity {

    public enum Purpose { MAINTENANCE_BILL, PARKING_PAYMENT }

    /**
     * CREATED = checkout open; PAID = provider confirmed the money (verified server-side); FAILED / CANCELLED = the
     * attempt failed or was closed by the payer (a new checkout can be opened); EXPIRED = never paid;
     * REFUND_PENDING / REFUNDED = money (partly) returned.
     */
    public enum Status {
        CREATED, PAID, FAILED, CANCELLED, EXPIRED, REFUND_PENDING, REFUNDED;

        public boolean moneyReceived() {
            return this == PAID || this == REFUND_PENDING || this == REFUNDED;
        }
    }

    /** APPLIED = the bill / parking payment was settled with it; NEEDS_REFUND = it could not be (already settled). */
    public enum Settlement { NONE, APPLIED, NEEDS_REFUND }

    public enum VerifiedBy { CHECKOUT, WEBHOOK, RECONCILIATION }

    @Column(name = "society_id", nullable = false, updatable = false)
    private UUID societyId;

    @Column(name = "flat_id", updatable = false)
    private UUID flatId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "purpose", nullable = false, updatable = false, length = 30)
    private Purpose purpose;

    @Column(name = "target_id", nullable = false, updatable = false)
    private UUID targetId;

    @Column(name = "description", nullable = false, length = 200)
    private String description;

    @Column(name = "amount", nullable = false, updatable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    private String currency;

    @Column(name = "provider", nullable = false, updatable = false, length = 20)
    private String provider;

    @Column(name = "provider_order_id", nullable = false, updatable = false, length = 64)
    private String providerOrderId;

    @Column(name = "provider_payment_id", length = 64)
    private String providerPaymentId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status = Status.CREATED;

    @Enumerated(EnumType.STRING)
    @Column(name = "settlement", nullable = false, length = 20)
    private Settlement settlement = Settlement.NONE;

    @Column(name = "method", length = 30)
    private String method;

    @Enumerated(EnumType.STRING)
    @Column(name = "verified_by", length = 20)
    private VerifiedBy verifiedBy;

    @Column(name = "failure_code", length = 60)
    private String failureCode;

    @Column(name = "failure_reason", length = 200)
    private String failureReason;

    @Column(name = "paid_at")
    private Instant paidAt;

    @Column(name = "refund_id", length = 64)
    private String refundId;

    @Column(name = "refunded_amount", precision = 12, scale = 2)
    private BigDecimal refundedAmount;

    @Column(name = "refunded_at")
    private Instant refundedAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    /** Amount in the currency's smallest unit (paise for INR), as the provider expects it. */
    public long amountSubunits() {
        return amount.movePointRight(2).longValueExact();
    }
}
