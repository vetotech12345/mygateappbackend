package com.mygateapp.billing.dto;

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

    public record BillLine(String label, Money amount) {
    }

    public record PaymentResponse(UUID id, Money amount, Instant paidAt, BillPayment.Method method, String reference) {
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
            List<PaymentResponse> payments) {
    }

    public record SummaryResponse(Money outstanding, long overdueCount, LocalDate nextDueDate) {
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
