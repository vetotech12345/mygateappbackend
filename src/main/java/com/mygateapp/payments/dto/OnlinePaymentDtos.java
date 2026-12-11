package com.mygateapp.payments.dto;

import com.mygateapp.parking.dto.ParkingRefs.Money;
import com.mygateapp.payments.entity.OnlinePaymentOrder;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Online payment API (Razorpay checkout). Amounts are always decided by the server. */
public final class OnlinePaymentDtos {

    private OnlinePaymentDtos() {
    }

    /** Pay a maintenance bill ({@code targetId} = bill id) or a pending parking payment (parking payment id). */
    public record CreateOrderRequest(
            @NotNull(message = "Choose what to pay") OnlinePaymentOrder.Purpose purpose,
            @NotNull(message = "Choose what to pay") UUID targetId) {
    }

    /** The three values Razorpay Checkout returns on success. */
    public record VerifyRequest(
            @NotBlank(message = "Payment id is required") @Size(max = 64) String providerPaymentId,
            @NotBlank(message = "Order id is required") @Size(max = 64) String providerOrderId,
            @NotBlank(message = "Signature is required") @Size(max = 128) String signature) {
    }

    /**
     * The checkout closed without success. {@code reason}: DISMISSED (the payer closed it) or FAILED (the provider
     * reported an error, with its {@code code} / {@code description}).
     */
    public record CancelRequest(
            @Size(max = 20) String reason,
            @Size(max = 60) String code,
            @Size(max = 200) String description) {
    }

    public record RefundRequest(@NotBlank(message = "Reason is required") @Size(max = 200) String reason) {
    }

    /** Options for Razorpay Checkout (Flutter {@code razorpay_flutter} {@code open(options)}). */
    public record Checkout(String keyId, String orderId, long amount, String currency, String name, String description,
                           Prefill prefill) {
    }

    public record Prefill(String name, String contact, String email) {
    }

    public record OrderEvent(String status, String source, String detail, Instant occurredAt) {
    }

    /**
     * {@code confirming} = the payer finished the checkout but the provider has not confirmed the money yet (refresh
     * with {@code GET .../{id}?refresh=true}). {@code checkout} is present only while the order is open.
     */
    public record OrderResponse(
            UUID id,
            OnlinePaymentOrder.Purpose purpose,
            UUID targetId,
            String description,
            Money amount,
            OnlinePaymentOrder.Status status,
            OnlinePaymentOrder.Settlement settlement,
            boolean confirming,
            String provider,
            String providerOrderId,
            String providerPaymentId,
            String method,
            String failureReason,
            Instant createdAt,
            Instant paidAt,
            Money refundedAmount,
            Instant refundedAt,
            Checkout checkout,
            List<OrderEvent> history) {
    }

    public record AvailabilityResponse(boolean available, String provider, boolean testMode) {
    }
}
