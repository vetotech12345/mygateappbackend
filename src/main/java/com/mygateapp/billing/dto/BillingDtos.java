package com.mygateapp.billing.dto;

import com.mygateapp.billing.entity.BillPayment;
import com.mygateapp.billing.entity.BillingSettings;
import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.common.dto.Refs;
import com.mygateapp.parking.dto.ParkingRefs.Money;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Advanced maintenance billing (V23): settings, receipts, payment history, dues and reconciliation. */
public final class BillingDtos {

    private BillingDtos() {
    }

    // ------------------------------------------------------------------ settings

    /**
     * The society's late fee policy and reminder schedule. Late fees apply to bills due on or after
     * {@code lateFeeEffectiveFrom}; reminder days are relative to the due date (-3 = three days before).
     */
    public record SettingsResponse(
            BillingSettings.LateFeeType lateFeeType,
            @Schema(description = "FLAT policies: the fee per charge") Money lateFeeAmount,
            @Schema(example = "2.00", description = "PERCENT policies: percent of the unpaid charges") String lateFeePercent,
            int lateFeeGraceDays,
            BillingSettings.Repeat lateFeeRepeat,
            @Schema(description = "Most late fee a bill can be charged in all; null = no cap") Money lateFeeCap,
            LocalDate lateFeeEffectiveFrom,
            boolean remindersEnabled,
            @Schema(example = "[-3, 0, 7]") List<Integer> reminderDays,
            Instant updatedAt) {
    }

    public record UpdateSettingsRequest(
            @NotNull(message = "Choose the late fee type") BillingSettings.LateFeeType lateFeeType,
            @DecimalMin(value = "1", message = "The late fee must be at least ₹1")
            @DecimalMax(value = "100000", message = "The late fee cannot be more than ₹1,00,000")
            @Digits(integer = 6, fraction = 2, message = "Use at most 2 decimal places") BigDecimal lateFeeAmount,
            @DecimalMin(value = "0.01", message = "The percentage must be more than zero")
            @DecimalMax(value = "25", message = "The percentage cannot be more than 25")
            @Digits(integer = 2, fraction = 2, message = "Use at most 2 decimal places") BigDecimal lateFeePercent,
            @Min(value = 0, message = "Grace days cannot be negative")
            @Max(value = 90, message = "Use at most 90 grace days") Integer lateFeeGraceDays,
            BillingSettings.Repeat lateFeeRepeat,
            @DecimalMin(value = "1", message = "The cap must be at least ₹1")
            @Digits(integer = 10, fraction = 2, message = "Use at most 2 decimal places") BigDecimal lateFeeCap,
            @Schema(description = "Defaults to today; cannot be moved into the past") LocalDate lateFeeEffectiveFrom,
            @NotNull(message = "Say whether to send reminders") Boolean remindersEnabled,
            @Size(max = 6, message = "Use at most 6 reminder days")
            List<@NotNull @Min(value = -30, message = "Reminders start at most 30 days before the due date")
                 @Max(value = 60, message = "Reminders end at most 60 days after the due date") Integer> reminderDays) {
    }

    // ------------------------------------------------------------------ receipts and payments

    /** A payment receipt: what was paid, as written when the payment was recorded. */
    public record ReceiptResponse(
            UUID id,
            @Schema(example = "GREENWOOD-MR-2026-1001") String receiptNumber,
            Instant issuedAt,
            String societyName,
            String societyAddress,
            UUID flatId,
            @Schema(example = "A-101") String flatLabel,
            @Schema(description = "Who paid online; null when the office recorded the payment") String payerName,
            UUID billId,
            String billNumber,
            @Schema(example = "2026-11-01") LocalDate billPeriod,
            Money amount,
            BillPayment.Method method,
            String reference,
            Instant paidAt,
            Money billTotal,
            Money balanceAfter,
            @Schema(description = "The office user who recorded it; null for online payments") String receivedBy) {
    }

    /** A payment in the payment history (newest first). */
    public record PaymentHistoryItem(
            UUID id,
            UUID billId,
            String billNumber,
            @Schema(example = "2026-11-01") LocalDate period,
            Refs.FlatRef flat,
            Money amount,
            Instant paidAt,
            BillPayment.Method method,
            String reference,
            UUID receiptId,
            String receiptNumber) {
    }

    // ------------------------------------------------------------------ office reports

    /** One flat's unpaid bills. */
    public record FlatDues(
            Refs.FlatRef flat,
            long unpaidBills,
            Money outstanding,
            @Schema(description = "Part of outstanding whose due date has passed") Money overdue,
            @Schema(description = "Late fees (not waived) included in outstanding") Money lateFees,
            LocalDate oldestDueDate) {
    }

    /** The society's outstanding dues, flat by flat (largest first), with the totals. */
    public record DuesResponse(
            Money outstanding,
            Money overdue,
            Money lateFees,
            long flatsWithDues,
            PageResponse<FlatDues> flats) {
    }

    public record MethodTotal(BillPayment.Method method, long payments, Money amount) {
    }

    /**
     * Online maintenance payments the provider confirmed in the period: applied to a bill, waiting for a refund
     * (the bill was settled meanwhile) or refunded.
     */
    public record OnlineTotals(
            long paidOrders,
            Money paidAmount,
            long applied,
            Money appliedAmount,
            long needsRefund,
            Money needsRefundAmount,
            long refunded,
            Money refundedAmount) {
    }

    /**
     * Something to look at. ORDER_NOT_RECORDED: the provider confirmed an online payment applied to a bill, but no
     * payment with its reference is on the bill. PAYMENT_WITHOUT_ORDER: an ONLINE payment on a bill without a confirmed
     * order. NEEDS_REFUND: money received for a bill that was settled meanwhile.
     */
    public record Mismatch(
            String type,
            @Schema(description = "The provider's payment id") String reference,
            Money amount,
            Instant paidAt,
            UUID orderId,
            UUID paymentId,
            UUID billId) {
    }

    /** Maintenance billing for a period (society dates, both included): billed, late fees, collected, online. */
    public record ReconciliationResponse(
            LocalDate from,
            LocalDate to,
            long billsIssued,
            @Schema(description = "Charges of the bills issued in the period, late fees excluded") Money billed,
            Money lateFeesCharged,
            Money lateFeesWaived,
            long billsWaived,
            @Schema(description = "What was left of the bills waived in the period") Money waivedAmount,
            List<MethodTotal> collected,
            Money collectedTotal,
            OnlineTotals online,
            List<Mismatch> mismatches) {
    }
}
