package com.mygateapp.billing.dto;

import com.mygateapp.billing.entity.BillLateFee;
import com.mygateapp.billing.entity.BillPayment;
import com.mygateapp.billing.entity.MaintenanceBill;
import com.mygateapp.common.dto.Refs;
import com.mygateapp.parking.dto.ParkingRefs.Money;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Wire format of Flutter {@code docs/AMENITY_BILLING_API.md} "Maintenance bills". */
public final class BillDtos {

    private BillDtos() {
    }

    /** DUE: not settled, oldest due date first. PAID: paid or waived, newest period first. */
    public enum BillScope { DUE, PAID }

    /** kind (V23): CHARGE, issued by the office, or LATE_FEE, added for paying late (see {@code lateFees}). */
    public record BillLine(String label, Money amount, MaintenanceBill.LineKind kind) {
    }

    /** receiptId / receiptNumber (V23): the payment's receipt, also as a PDF. */
    public record PaymentResponse(UUID id, Money amount, Instant paidAt, BillPayment.Method method, String reference,
                                  UUID receiptId, String receiptNumber) {
    }

    /**
     * A late fee charged to the bill (V23). percent and base: for a percentage policy, the rate and the unpaid charges
     * it was applied to (null for a flat fee). WAIVED fees are no longer part of the bill total.
     */
    public record LateFeeResponse(
            UUID id,
            int chargeNo,
            @Schema(example = "2026-11-21") LocalDate chargedOn,
            Money amount,
            @Schema(example = "2.00") String percent,
            Money base,
            BillLateFee.Status status,
            Instant waivedAt,
            String waiveNote) {
    }

    /** The late fee the bill gets on {@code chargeOn} if it is still unpaid (V23). */
    public record UpcomingLateFee(
            @Schema(example = "2026-11-21") LocalDate chargeOn,
            Money amount,
            @Schema(example = "2.00", description = "Percentage policies only") String percent,
            @Schema(description = "Charged again every month the bill stays unpaid") boolean monthly) {
    }

    public record BillResponse(
            UUID id,
            String billNumber,
            Refs.FlatRef flat,
            @Schema(example = "2026-11-01") LocalDate period,
            Instant issuedAt,
            @Schema(example = "2026-11-15") LocalDate dueDate,
            List<BillLine> lines,
            Money total,
            Money paid,
            MaintenanceBill.Status status,
            String note,
            List<PaymentResponse> payments,
            List<LateFeeResponse> lateFees,
            @Schema(description = "Null when no late fee is coming (no policy, bill settled, cap reached...)")
            UpcomingLateFee upcomingLateFee) {
    }

    /**
     * overdueAmount (V23): what is left of the overdue bills. lateFees (V23): late fees, not waived, on the bills still
     * to pay (already part of outstanding).
     */
    public record SummaryResponse(Money outstanding, long overdueCount, LocalDate nextDueDate, Money overdueAmount,
                                  Money lateFees) {
    }

    // ----------------------------------------------------------- society office

    public record LineRequest(
            @NotBlank(message = "Name each line") @Size(max = 80, message = "Keep line names under 80 characters") String label,
            @NotNull(message = "Enter the amount of each line")
            @Digits(integer = 10, fraction = 2, message = "Use at most 2 decimal places") BigDecimal amount) {
    }

    public record IssueBillRequest(
            @NotNull(message = "flatId is required") UUID flatId,
            @NotNull(message = "Choose the billing month") @Schema(example = "2026-11-01") LocalDate period,
            @NotNull(message = "Choose the due date") @Schema(example = "2026-11-15") LocalDate dueDate,
            @NotNull(message = "Add the bill lines") @Size(min = 1, max = 20, message = "Add 1-20 lines") List<@Valid LineRequest> lines,
            @Size(max = 200, message = "Keep the note under 200 characters") String note) {
    }

    public record RecordPaymentRequest(
            @NotNull(message = "Enter the amount")
            @DecimalMin(value = "0.01", message = "The amount must be more than zero")
            @Digits(integer = 10, fraction = 2, message = "Use at most 2 decimal places") BigDecimal amount,
            @NotNull(message = "Choose how it was paid") BillPayment.Method method,
            @Size(max = 60, message = "Keep the reference under 60 characters") String reference,
            @Schema(description = "When it was paid; defaults to now") Instant paidAt) {
    }

    public record WaiveRequest(@Size(max = 200, message = "Keep the note under 200 characters") String note) {
    }
}
