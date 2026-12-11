package com.mygateapp.payments.controller;

import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.payments.dto.OnlinePaymentDtos;
import com.mygateapp.payments.entity.OnlinePaymentOrder;
import com.mygateapp.payments.service.OnlinePaymentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/payments")
@Tag(name = "Online payments", description = "Razorpay checkout for maintenance bills and pending parking payments")
public class OnlinePaymentController {

    private final OnlinePaymentService service;

    public OnlinePaymentController(OnlinePaymentService service) {
        this.service = service;
    }

    @GetMapping("/online/availability")
    @Operation(summary = "Whether online payment can be offered (provider configured), and in test mode")
    public OnlinePaymentDtos.AvailabilityResponse availability() {
        return service.availability();
    }

    @PostMapping("/online/orders")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Resident: open a checkout for a bill (MAINTENANCE_BILL) or a pending parking payment "
            + "(PARKING_PAYMENT)", description = "The server sets the amount. An open checkout for the same target is "
            + "returned again (no double charge). 503 ONLINE_PAYMENT_UNAVAILABLE, 409 BILL_SETTLED / NOTHING_TO_PAY.")
    public OnlinePaymentDtos.OrderResponse create(@Valid @RequestBody OnlinePaymentDtos.CreateOrderRequest request) {
        return service.create(request);
    }

    @PostMapping("/online/orders/{id}/verify")
    @Operation(summary = "Hand back the checkout result (payment id, order id, signature)",
            description = "The signature is checked and the payment confirmed with the provider before anything is "
                    + "marked paid. confirming=true: not confirmed yet, poll GET ...?refresh=true. 400 PAYMENT_SIGNATURE_INVALID.")
    public OnlinePaymentDtos.OrderResponse verify(@PathVariable UUID id,
                                                  @Valid @RequestBody OnlinePaymentDtos.VerifyRequest request) {
        return service.verify(id, request);
    }

    @PostMapping("/online/orders/{id}/cancel")
    @Operation(summary = "The checkout was closed or failed. A payment that went through anyway still counts.")
    public OnlinePaymentDtos.OrderResponse cancel(@PathVariable UUID id,
                                                  @Valid @RequestBody(required = false) OnlinePaymentDtos.CancelRequest request) {
        return service.cancel(id, request);
    }

    @GetMapping("/online/orders/{id}")
    @Operation(summary = "One online payment with its history; refresh=true asks the provider about an open checkout")
    public OnlinePaymentDtos.OrderResponse get(@PathVariable UUID id,
                                               @RequestParam(defaultValue = "false") boolean refresh) {
        return service.get(id, refresh);
    }

    @GetMapping("/online/orders")
    @Operation(summary = "Transaction history: the caller's online payments; office (BILL_VIEW / PARKING_LOG_VIEW) "
            + "with society=true sees the whole society, e.g. settlement=NEEDS_REFUND")
    public PageResponse<OnlinePaymentDtos.OrderResponse> list(
            @RequestParam(defaultValue = "false") boolean society,
            @RequestParam(required = false) OnlinePaymentOrder.Purpose purpose,
            @RequestParam(required = false) OnlinePaymentOrder.Status status,
            @RequestParam(required = false) OnlinePaymentOrder.Settlement settlement,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return service.list(society, purpose, status, settlement, page, size);
    }

    @PostMapping("/online/orders/{id}/refund")
    @Operation(summary = "Office: refund an online payment that could not be applied (settlement NEEDS_REFUND)",
            description = "Maintenance needs BILL_WAIVE, parking PARKING_PAYMENT_MANAGE.")
    public OnlinePaymentDtos.OrderResponse refund(@PathVariable UUID id,
                                                  @Valid @RequestBody OnlinePaymentDtos.RefundRequest request) {
        return service.refund(id, request);
    }

    /** Public (no token): authenticated by the HMAC signature of the raw body. */
    @PostMapping("/razorpay/webhook")
    @SecurityRequirements
    @Operation(summary = "Razorpay webhook (signature-verified, idempotent per X-Razorpay-Event-Id)")
    public Map<String, String> webhook(@RequestBody byte[] body,
                                       @RequestHeader(name = "X-Razorpay-Signature", required = false) String signature,
                                       @RequestHeader(name = "X-Razorpay-Event-Id", required = false) String eventId) {
        return Map.of("outcome", service.handleWebhook(body, signature, eventId));
    }
}
