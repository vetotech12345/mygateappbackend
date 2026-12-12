package com.mygateapp.payments.service;

import com.mygateapp.audit.service.AuditService;
import com.mygateapp.billing.service.MaintenanceBillService;
import com.mygateapp.common.Hashing;
import com.mygateapp.common.Ids;
import com.mygateapp.common.Pages;
import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.notifications.entity.Notification;
import com.mygateapp.notifications.enums.NotificationType;
import com.mygateapp.notifications.service.NotificationService;
import com.mygateapp.parking.dto.ParkingRefs.Money;
import com.mygateapp.parkingpayment.service.OnlinePaymentGateway;
import com.mygateapp.parkingpayment.service.ParkingPaymentService;
import com.mygateapp.payments.config.PaymentProperties;
import com.mygateapp.payments.dto.OnlinePaymentDtos;
import com.mygateapp.payments.dto.OnlinePaymentDtos.OrderResponse;
import com.mygateapp.payments.entity.OnlinePaymentOrder;
import com.mygateapp.payments.entity.OnlinePaymentOrder.Purpose;
import com.mygateapp.payments.entity.OnlinePaymentOrder.Settlement;
import com.mygateapp.payments.entity.OnlinePaymentOrder.Status;
import com.mygateapp.payments.entity.OnlinePaymentOrder.VerifiedBy;
import com.mygateapp.payments.entity.OnlinePaymentOrderEvent;
import com.mygateapp.payments.entity.OnlinePaymentOrderEvent.Source;
import com.mygateapp.payments.entity.PaymentWebhookEvent;
import com.mygateapp.payments.gateway.RazorpayClient;
import com.mygateapp.payments.gateway.RazorpayGateway;
import com.mygateapp.payments.repository.OnlinePaymentOrderEventRepository;
import com.mygateapp.payments.repository.OnlinePaymentOrderRepository;
import com.mygateapp.payments.repository.PaymentWebhookEventRepository;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Permission;
import com.mygateapp.users.entity.User;
import com.mygateapp.users.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import tools.jackson.databind.JsonNode;

/**
 * Online payments through one platform Razorpay account.
 *
 * <ol>
 *   <li>A resident opens a checkout for a bill or a pending parking payment: the server computes the amount, creates
 *       the provider order and returns the checkout options. An open checkout for the same target is reused, so
 *       pressing "Pay" twice never charges twice.</li>
 *   <li>The app hands back the checkout result. The server checks its signature AND fetches the payment from the
 *       provider (capturing it if only authorized). Only then is the order PAID and the bill / parking payment
 *       settled. A client "success" alone never marks anything paid.</li>
 *   <li>Signature-verified webhooks (idempotent per event id) and a reconciliation job confirm payments whose app
 *       callback was lost, record failures and track refunds.</li>
 * </ol>
 * Captured money is never ignored: if the target was settled meanwhile (paid in cash, waived, paid by someone else),
 * the order stays PAID with settlement NEEDS_REFUND and the office is told to refund it.
 *
 * <p>Provider calls are made outside database transactions; each state change runs in its own short transaction
 * under a row lock.
 */
@Service
public class OnlinePaymentService {

    private static final Logger log = LoggerFactory.getLogger(OnlinePaymentService.class);
    static final String PROVIDER = "razorpay";
    /** Another flat member's checkout younger than this blocks a second one (two people paying the same bill). */
    static final Duration CONCURRENT_CHECKOUT_GUARD = Duration.ofMinutes(15);
    /** Open checkouts are checked with the provider on every run from this age ... */
    static final Duration RECONCILE_AFTER = Duration.ofMinutes(2);
    /** ... up to this age; older ones once more when they expire. */
    static final Duration RECONCILE_WINDOW = Duration.ofHours(1);
    private static final int RECONCILE_BATCH = 100;

    private final OnlinePaymentOrderRepository orders;
    private final OnlinePaymentOrderEventRepository orderEvents;
    private final PaymentWebhookEventRepository webhooks;
    private final OnlinePaymentGateway gateway;
    private final MaintenanceBillService bills;
    private final ParkingPaymentService parkingPayments;
    private final NotificationService notifications;
    private final AuditService audit;
    private final AccessService access;
    private final UserRepository users;
    private final PaymentProperties properties;
    private final TransactionTemplate transactions;
    private final TransactionTemplate readOnly;
    private final Clock clock;

    public OnlinePaymentService(OnlinePaymentOrderRepository orders, OnlinePaymentOrderEventRepository orderEvents,
                                PaymentWebhookEventRepository webhooks, OnlinePaymentGateway gateway,
                                MaintenanceBillService bills, ParkingPaymentService parkingPayments,
                                NotificationService notifications, AuditService audit, AccessService access,
                                UserRepository users, PaymentProperties properties,
                                PlatformTransactionManager transactionManager, Clock clock) {
        this.orders = orders;
        this.orderEvents = orderEvents;
        this.webhooks = webhooks;
        this.gateway = gateway;
        this.bills = bills;
        this.parkingPayments = parkingPayments;
        this.notifications = notifications;
        this.audit = audit;
        this.access = access;
        this.users = users;
        this.properties = properties;
        this.transactions = new TransactionTemplate(transactionManager);
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
        this.clock = clock;
    }

    public OnlinePaymentDtos.AvailabilityResponse availability() {
        boolean available = gateway.isAvailable();
        return new OnlinePaymentDtos.AvailabilityResponse(available, available ? gateway.providerName() : null,
                available && properties.razorpay().testMode());
    }

    // ================================================================ checkout

    private record Charge(UUID societyId, UUID flatId, BigDecimal amount, String currency, String description) {
    }

    public OrderResponse create(OnlinePaymentDtos.CreateOrderRequest request) {
        RazorpayClient client = client();
        UUID userId = access.currentUserId();
        Charge charge = readOnly.execute(status -> charge(request.purpose(), request.targetId()));
        Instant now = clock.instant();

        Optional<OnlinePaymentOrder> open = orders.findByPurposeAndTargetIdAndStatus(request.purpose(), request.targetId(),
                Status.CREATED);
        if (open.isPresent()) {
            OnlinePaymentOrder existing = open.get();
            boolean sameCheckout = existing.getUserId().equals(userId) && existing.getAmount().compareTo(charge.amount()) == 0
                    && existing.getExpiresAt().isAfter(now);
            if (sameCheckout) {
                return response(existing, true, false);
            }
            if (!existing.getUserId().equals(userId)
                    && existing.getCreatedAt().isAfter(now.minus(CONCURRENT_CHECKOUT_GUARD))) {
                throw new ApiException(ErrorCode.PAYMENT_INVALID_STATE,
                        "Someone in your flat is paying this right now. Check again in a few minutes.");
            }
            // The amount changed (part paid at the office) or the checkout is stale: close it after a last check.
            reconcile(existing.getId());
            transactions.executeWithoutResult(status -> orders.findByIdForUpdate(existing.getId())
                    .filter(o -> o.getStatus() == Status.CREATED)
                    .ifPresent(o -> close(o, Status.CANCELLED, null, "Replaced by a new checkout", Source.SYSTEM)));
            // The last check may have settled the target: compute the charge again.
            charge = readOnly.execute(status -> charge(request.purpose(), request.targetId()));
        }

        String receipt = "SG-" + UUID.randomUUID().toString().replace("-", "");
        Map<String, String> notes = new LinkedHashMap<>();
        notes.put("purpose", request.purpose().name());
        notes.put("targetId", request.targetId().toString());
        notes.put("societyId", charge.societyId().toString());
        long subunits = charge.amount().movePointRight(2).longValueExact();
        String providerOrderId = client.createOrder(subunits, charge.currency(), receipt, notes);

        Charge finalCharge = charge;
        try {
            return transactions.execute(status -> {
                OnlinePaymentOrder order = new OnlinePaymentOrder();
                order.setSocietyId(finalCharge.societyId());
                order.setFlatId(finalCharge.flatId());
                order.setUserId(userId);
                order.setPurpose(request.purpose());
                order.setTargetId(request.targetId());
                order.setDescription(finalCharge.description());
                order.setAmount(finalCharge.amount());
                order.setCurrency(finalCharge.currency());
                order.setProvider(PROVIDER);
                order.setProviderOrderId(providerOrderId);
                order.setStatus(Status.CREATED);
                order.setExpiresAt(clock.instant().plus(properties.orderTtl()));
                orders.saveAndFlush(order);
                event(order, Source.APP, "Checkout opened for " + rupees(order.getAmount()));
                return response(order, true, false);
            });
        } catch (DataIntegrityViolationException e) {
            // Another tap opened a checkout at the same moment: use that one.
            return orders.findByPurposeAndTargetIdAndStatus(request.purpose(), request.targetId(), Status.CREATED)
                    .map(o -> response(o, true, false))
                    .orElseThrow(() -> new ApiException(ErrorCode.PAYMENT_INVALID_STATE));
        }
    }

    private Charge charge(Purpose purpose, UUID targetId) {
        return switch (purpose) {
            case MAINTENANCE_BILL -> {
                MaintenanceBillService.OnlineCharge c = bills.onlineCharge(targetId);
                yield new Charge(c.societyId(), c.flatId(), c.amount(), c.currency(), c.description());
            }
            case PARKING_PAYMENT -> {
                ParkingPaymentService.OnlineCharge c = parkingPayments.onlineCharge(targetId);
                yield new Charge(c.societyId(), c.flatId(), c.amount(), c.currency(), c.description());
            }
        };
    }

    /** The app's checkout succeeded: verify the signature, then confirm the payment with the provider. */
    public OrderResponse verify(UUID orderId, OnlinePaymentDtos.VerifyRequest request) {
        RazorpayClient client = client();
        OnlinePaymentOrder order = readOnly.execute(status -> visibleOrder(orderId));
        if (!order.getProviderOrderId().equals(request.providerOrderId().trim())
                || !client.checkoutSignatureValid(order.getProviderOrderId(), request.providerPaymentId().trim(),
                request.signature())) {
            transactions.executeWithoutResult(status -> {
                event(order, Source.CHECKOUT, "Checkout result rejected: signature does not match");
                audit.record(order.getSocietyId(), "ONLINE_PAYMENT_SIGNATURE_INVALID", "ONLINE_PAYMENT", order.getId(),
                        "Online payment result with an invalid signature", Map.of("purpose", order.getPurpose().name()));
            });
            throw new ApiException(ErrorCode.PAYMENT_SIGNATURE_INVALID);
        }
        if (!order.getStatus().moneyReceived()) {
            try {
                RazorpayClient.Payment payment = client.fetchPayment(request.providerPaymentId().trim());
                if (!order.getProviderOrderId().equals(payment.orderId())) {
                    throw new ApiException(ErrorCode.PAYMENT_SIGNATURE_INVALID);
                }
                handlePayment(order.getId(), payment, VerifiedBy.CHECKOUT, Source.CHECKOUT, client);
            } catch (ApiException e) {
                if (e.code() != ErrorCode.PAYMENT_PROVIDER_ERROR) {
                    throw e;
                }
                // Provider unreachable: the webhook or the reconciliation job will confirm it.
                log.warn("Could not confirm online payment for order {} now; it will be reconciled", orderId);
            }
        }
        return readOnly.execute(status -> {
            OnlinePaymentOrder current = orders.findById(orderId).orElseThrow();
            return response(current, false, current.getStatus() == Status.CREATED, history(current));
        });
    }

    /** The checkout closed without success (dismissed or failed). A payment that did go through still counts. */
    public OrderResponse cancel(UUID orderId, OnlinePaymentDtos.CancelRequest request) {
        OnlinePaymentOrder order = readOnly.execute(status -> visibleOrder(orderId));
        if (order.getStatus() == Status.CREATED) {
            reconcile(orderId);
            boolean failed = request != null && "FAILED".equalsIgnoreCase(request.reason());
            String code = request == null ? null : request.code();
            String description = request == null ? null : request.description();
            transactions.executeWithoutResult(status -> orders.findByIdForUpdate(orderId)
                    .filter(o -> o.getStatus() == Status.CREATED)
                    .ifPresent(o -> close(o, failed ? Status.FAILED : Status.CANCELLED, code,
                            failed ? (description == null ? "Payment failed" : description) : "Closed by the payer",
                            Source.APP)));
        }
        return get(orderId, false);
    }

    public OrderResponse get(UUID orderId, boolean refresh) {
        OnlinePaymentOrder order = readOnly.execute(status -> visibleOrder(orderId));
        if (refresh && order.getStatus() == Status.CREATED && gateway.isAvailable()) {
            reconcile(orderId);
        }
        return readOnly.execute(status -> {
            OnlinePaymentOrder current = orders.findById(orderId).orElseThrow();
            return response(current, current.getStatus() == Status.CREATED, false, history(current));
        });
    }

    /** The caller's payments (as payer or resident of the flat). Office: {@code society=true} lists the whole society. */
    public PageResponse<OrderResponse> list(boolean society, Purpose purpose, Status status, Settlement settlement,
                                            Integer page, Integer size) {
        return readOnly.execute(tx -> {
            UUID societyId = access.currentSocietyId();
            if (society) {
                access.requireAny(societyId, Permission.BILL_VIEW, Permission.PARKING_LOG_VIEW);
                return PageResponse.of(orders.search(societyId, status, settlement, purpose, Pages.of(page, size)),
                        o -> response(o, false, false));
            }
            return PageResponse.of(orders.findMine(societyId, access.currentUserId(),
                            Ids.orNil(access.access().flatIdsIn(societyId)), purpose, Pages.of(page, size)),
                    o -> response(o, false, false));
        });
    }

    /** Office: refund an online payment that could not be applied (settlement NEEDS_REFUND). */
    public OrderResponse refund(UUID orderId, OnlinePaymentDtos.RefundRequest request) {
        RazorpayClient client = client();
        OnlinePaymentOrder order = readOnly.execute(status -> {
            OnlinePaymentOrder o = orders.findById(orderId).orElseThrow(() -> new ApiException(ErrorCode.ONLINE_ORDER_NOT_FOUND));
            access.ensureInScope(o.getSocietyId(), ErrorCode.ONLINE_ORDER_NOT_FOUND);
            access.require(o.getSocietyId(), o.getPurpose() == Purpose.MAINTENANCE_BILL
                    ? Permission.BILL_WAIVE : Permission.PARKING_PAYMENT_MANAGE);
            return o;
        });
        if (order.getStatus() != Status.PAID || order.getSettlement() != Settlement.NEEDS_REFUND) {
            throw new ApiException(ErrorCode.PAYMENT_INVALID_STATE,
                    "Only online payments that could not be applied can be refunded here.");
        }
        RazorpayClient.Refund refund = client.refund(order.getProviderPaymentId(), order.amountSubunits(),
                Map.of("orderId", order.getId().toString(), "reason", request.reason().trim()));
        transactions.executeWithoutResult(status -> orders.findByIdForUpdate(orderId).ifPresent(o -> {
            if (o.getStatus() == Status.PAID) {
                o.setRefundId(refund.id());
                o.setStatus("processed".equals(refund.status()) ? Status.REFUNDED : Status.REFUND_PENDING);
                if (o.getStatus() == Status.REFUNDED) {
                    o.setRefundedAmount(o.getAmount());
                    o.setRefundedAt(clock.instant());
                }
                event(o, Source.OFFICE, "Refund " + refund.id() + " requested: " + request.reason().trim());
                audit.record(o.getSocietyId(), "ONLINE_PAYMENT_REFUND_REQUESTED", "ONLINE_PAYMENT", o.getId(),
                        "Refund of " + rupees(o.getAmount()) + " requested", Map.of("reason", request.reason().trim()));
            }
        }));
        return get(orderId, false);
    }

    // ================================================================ webhook

    /**
     * Handles one Razorpay webhook. The signature is checked on the raw body; an event id seen before is ignored.
     * Returns the outcome (for the log and the stored event). Throws on processing errors so the provider retries.
     */
    public String handleWebhook(byte[] body, String signature, String eventIdHeader) {
        if (!(gateway instanceof RazorpayGateway razorpay)) {
            throw new ApiException(ErrorCode.ONLINE_PAYMENT_UNAVAILABLE);
        }
        RazorpayClient client = razorpay.client();
        if (!client.webhookSignatureValid(body, signature)) {
            log.warn("Rejected a payment webhook with an invalid signature");
            throw new ApiException(ErrorCode.PAYMENT_WEBHOOK_REJECTED);
        }
        JsonNode root;
        try {
            root = RazorpayClient.parse(body);
        } catch (RuntimeException e) {
            throw ApiException.field("body", "Not JSON");
        }
        String sha = java.util.HexFormat.of().formatHex(Hashing.sha256(body));
        String eventId = StringUtils.hasText(eventIdHeader) ? eventIdHeader.trim() : "sha256:" + sha;
        if (eventId.length() > 100) {
            eventId = eventId.substring(0, 100);
        }
        if (webhooks.existsByProviderAndEventId(PROVIDER, eventId)) {
            return "DUPLICATE";
        }
        String type = text(root.path("event"));
        JsonNode paymentNode = root.path("payload").path("payment").path("entity");
        JsonNode refundNode = root.path("payload").path("refund").path("entity");
        RazorpayClient.Payment payment = paymentNode.isMissingNode() || paymentNode.isNull() ? null : paymentOf(paymentNode);

        String outcome = switch (type == null ? "" : type) {
            case "payment.captured", "order.paid", "payment.authorized" -> onPaymentEvent(payment, client);
            case "payment.failed" -> onPaymentEvent(payment, client);
            case "refund.created", "refund.processed", "refund.failed" ->
                    refundNode.isMissingNode() ? "NO_REFUND" : onRefundEvent(type, refundNode);
            default -> "IGNORED";
        };
        String finalEventId = eventId;
        try {
            transactions.executeWithoutResult(status -> {
                PaymentWebhookEvent record = new PaymentWebhookEvent();
                record.setProvider(PROVIDER);
                record.setEventId(finalEventId);
                record.setEventType(type == null ? "unknown" : truncate(type, 60));
                record.setProviderOrderId(payment == null ? null : payment.orderId());
                record.setProviderPaymentId(payment == null ? null : payment.id());
                record.setPayloadSha256(sha);
                record.setOutcome(outcome);
                record.setReceivedAt(clock.instant());
                webhooks.saveAndFlush(record);
            });
        } catch (DataIntegrityViolationException e) {
            return "DUPLICATE";
        }
        return outcome;
    }

    private String onPaymentEvent(RazorpayClient.Payment payment, RazorpayClient client) {
        if (payment == null || payment.orderId() == null) {
            return "NO_ORDER";
        }
        Optional<UUID> orderId = orders.findByProviderAndProviderOrderId(PROVIDER, payment.orderId())
                .map(OnlinePaymentOrder::getId);
        if (orderId.isEmpty()) {
            return "UNKNOWN_ORDER";
        }
        return handlePayment(orderId.get(), payment, VerifiedBy.WEBHOOK, Source.WEBHOOK, client);
    }

    private String onRefundEvent(String type, JsonNode refundNode) {
        String paymentId = text(refundNode.path("payment_id"));
        String refundId = text(refundNode.path("id"));
        long amount = refundNode.path("amount").asLong();
        if (paymentId == null) {
            return "NO_PAYMENT";
        }
        return transactions.execute(status -> orders.findByProviderPaymentForUpdate(PROVIDER, paymentId).map(o -> {
            switch (type) {
                case "refund.processed" -> {
                    o.setStatus(Status.REFUNDED);
                    o.setRefundId(refundId);
                    o.setRefundedAmount(BigDecimal.valueOf(amount).movePointLeft(2));
                    o.setRefundedAt(clock.instant());
                    event(o, Source.WEBHOOK, "Refund " + refundId + " processed: " + rupees(o.getRefundedAmount()));
                    if (o.getSettlement() == Settlement.APPLIED) {
                        // Refunded in the provider's dashboard after it was applied: the office must reverse it.
                        notifyOffice(o, "Online payment refunded",
                                rupees(o.getRefundedAmount()) + " of \"" + o.getDescription()
                                        + "\" was refunded by the payment provider. Update the records by hand.");
                    }
                    notifications.notifyUsers(List.of(o.getUserId()), o.getSocietyId(), notificationType(o),
                            "Refund processed", rupees(o.getRefundedAmount()) + " for \"" + o.getDescription()
                                    + "\" is on its way back to you.", referenceType(o), o.getTargetId());
                }
                case "refund.created" -> {
                    if (o.getStatus() == Status.PAID) {
                        o.setStatus(Status.REFUND_PENDING);
                    }
                    o.setRefundId(refundId);
                    event(o, Source.WEBHOOK, "Refund " + refundId + " created");
                }
                default -> {
                    if (o.getStatus() == Status.REFUND_PENDING) {
                        o.setStatus(Status.PAID);
                    }
                    event(o, Source.WEBHOOK, "Refund " + refundId + " failed");
                    notifyOffice(o, "Refund failed", "The refund of \"" + o.getDescription() + "\" failed. Try again.");
                }
            }
            return "REFUND_" + type.substring("refund.".length()).toUpperCase();
        }).orElse("UNKNOWN_PAYMENT"));
    }

    // ========================================================== reconciliation

    /** Confirms open checkouts whose result never reached the server, and closes expired ones. */
    @Scheduled(fixedDelayString = "${app.jobs.payment-reconcile-delay:PT5M}", initialDelayString = "PT1M")
    public int reconcileOpenOrders() {
        if (!gateway.isAvailable()) {
            return 0;
        }
        Instant now = clock.instant();
        List<UUID> open = orders.findOpenIdsToReconcile(now.minus(RECONCILE_WINDOW), now.minus(RECONCILE_AFTER), now,
                PageRequest.of(0, RECONCILE_BATCH));
        int changed = 0;
        for (UUID id : open) {
            try {
                if (reconcile(id)) {
                    changed++;
                }
            } catch (RuntimeException e) {
                log.warn("Reconciling online payment order {} failed: {}", id, e.getClass().getSimpleName());
            }
        }
        return changed;
    }

    /** Checks one open order with the provider. True when its status changed. */
    boolean reconcile(UUID orderId) {
        if (!(gateway instanceof RazorpayGateway razorpay)) {
            return false;
        }
        OnlinePaymentOrder order = orders.findById(orderId).orElse(null);
        if (order == null || order.getStatus() != Status.CREATED) {
            return false;
        }
        List<RazorpayClient.Payment> payments;
        try {
            payments = razorpay.client().fetchOrderPayments(order.getProviderOrderId());
        } catch (ApiException e) {
            return false;
        }
        Optional<RazorpayClient.Payment> settled = payments.stream()
                .filter(p -> p.captured() || p.authorized()).findFirst();
        if (settled.isPresent()) {
            handlePayment(orderId, settled.get(), VerifiedBy.RECONCILIATION, Source.RECONCILIATION, razorpay.client());
            return true;
        }
        if (!order.getExpiresAt().isAfter(clock.instant())) {
            return Boolean.TRUE.equals(transactions.execute(status -> orders.findByIdForUpdate(orderId)
                    .filter(o -> o.getStatus() == Status.CREATED)
                    .map(o -> {
                        close(o, Status.EXPIRED, null, "Not paid in time", Source.RECONCILIATION);
                        return true;
                    }).orElse(false)));
        }
        return false;
    }

    // ================================================================ core

    /** Applies what the provider says about one payment of the order. Captures authorized payments first. */
    private String handlePayment(UUID orderId, RazorpayClient.Payment payment, VerifiedBy verifiedBy, Source source,
                                 RazorpayClient client) {
        OnlinePaymentOrder order = orders.findById(orderId).orElseThrow();
        RazorpayClient.Payment current = payment;
        if (current.authorized()) {
            try {
                current = client.capture(current.id(), order.amountSubunits(), order.getCurrency());
            } catch (ApiException e) {
                // Maybe captured meanwhile (auto-capture): look again.
                current = client.fetchPayment(current.id());
            }
        }
        if (current.captured()) {
            RazorpayClient.Payment captured = current;
            return transactions.execute(status -> applyCaptured(orderId, captured, verifiedBy, source));
        }
        if (current.failed()) {
            RazorpayClient.Payment failed = current;
            String reason = failed.errorDescription() == null ? "Payment failed" : failed.errorDescription();
            if (source == Source.WEBHOOK) {
                // One failed attempt: the payer can still retry in the same checkout, so the order stays open.
                transactions.executeWithoutResult(status -> orders.findByIdForUpdate(orderId)
                        .filter(o -> o.getStatus() == Status.CREATED)
                        .ifPresent(o -> {
                            o.setFailureCode(failed.errorCode() == null ? null : truncate(failed.errorCode(), 60));
                            o.setFailureReason(truncate(reason, 200));
                            orders.saveAndFlush(o);
                            event(o, source, "Attempt " + failed.id() + " failed: " + reason);
                        }));
                return "ATTEMPT_FAILED";
            }
            transactions.executeWithoutResult(status -> orders.findByIdForUpdate(orderId)
                    .filter(o -> o.getStatus() == Status.CREATED)
                    .ifPresent(o -> close(o, Status.FAILED, failed.errorCode(), reason, source)));
            return "FAILED";
        }
        return "PENDING";
    }

    private String applyCaptured(UUID orderId, RazorpayClient.Payment payment, VerifiedBy verifiedBy, Source source) {
        OnlinePaymentOrder order = orders.findByIdForUpdate(orderId).orElseThrow();
        if (order.getStatus().moneyReceived()) {
            if (payment.id().equals(order.getProviderPaymentId())) {
                return "ALREADY_APPLIED";
            }
            event(order, source, "A second payment " + payment.id() + " was captured for this checkout: refund it");
            audit.record(order.getSocietyId(), "ONLINE_PAYMENT_DUPLICATE", "ONLINE_PAYMENT", order.getId(),
                    "Second online payment captured for one checkout", Map.of("paymentId", payment.id()));
            notifyOffice(order, "Duplicate online payment", "A second payment was received for \"" + order.getDescription()
                    + "\" (" + payment.id() + "). Refund it from the payment provider's dashboard.");
            return "DUPLICATE_PAYMENT";
        }
        Instant now = clock.instant();
        boolean amountMatches = payment.amount() == order.amountSubunits()
                && (payment.currency() == null || order.getCurrency().equalsIgnoreCase(payment.currency()));
        order.setStatus(Status.PAID);
        order.setProviderPaymentId(payment.id());
        order.setMethod(payment.method());
        order.setVerifiedBy(verifiedBy);
        order.setPaidAt(now);
        order.setFailureCode(null);
        order.setFailureReason(null);
        boolean applied = amountMatches && switch (order.getPurpose()) {
            case MAINTENANCE_BILL -> bills.settleOnline(order.getTargetId(), order.getAmount(), payment.id(), now,
                    order.getUserId());
            case PARKING_PAYMENT -> parkingPayments.settleOnline(order.getTargetId(), order.getAmount(), payment.id());
        };
        order.setSettlement(applied ? Settlement.APPLIED : Settlement.NEEDS_REFUND);
        orders.saveAndFlush(order);
        event(order, source, "Paid " + rupees(order.getAmount())
                + (payment.method() == null ? "" : " by " + payment.method()) + " (" + payment.id() + ")"
                + (applied ? "" : amountMatches ? "; already settled, to be refunded" : "; amount differs, to be refunded"));
        audit.record(order.getSocietyId(), "ONLINE_PAYMENT_RECEIVED", "ONLINE_PAYMENT", order.getId(),
                "Online payment of " + rupees(order.getAmount()) + " received",
                Map.of("purpose", order.getPurpose().name(), "settlement", order.getSettlement().name(),
                        "paymentId", payment.id(), "verifiedBy", verifiedBy.name()));
        if (!applied) {
            notifications.notifyUsers(List.of(order.getUserId()), order.getSocietyId(), notificationType(order),
                    "Payment received", rupees(order.getAmount()) + " was received but \"" + order.getDescription()
                            + "\" was already settled. The society office will refund it.",
                    referenceType(order), order.getTargetId());
            notifyOffice(order, "Online payment to refund", rupees(order.getAmount()) + " was paid online for \""
                    + order.getDescription() + "\", which was already settled. Refund it.");
        }
        return applied ? "APPLIED" : "NEEDS_REFUND";
    }

    private void close(OnlinePaymentOrder order, Status status, String code, String reason, Source source) {
        order.setStatus(status);
        order.setFailureCode(code == null ? null : truncate(code, 60));
        order.setFailureReason(reason == null ? null : truncate(reason, 200));
        orders.saveAndFlush(order);
        event(order, source, status.name().charAt(0) + status.name().substring(1).toLowerCase()
                + (reason == null ? "" : ": " + reason));
    }

    // ================================================================ helpers

    private RazorpayClient client() {
        if (gateway instanceof RazorpayGateway razorpay) {
            return razorpay.client();
        }
        throw new ApiException(ErrorCode.ONLINE_PAYMENT_UNAVAILABLE);
    }

    /** The payer, a resident of the order's flat, or the office (finance / parking view) of its society. */
    private OnlinePaymentOrder visibleOrder(UUID orderId) {
        OnlinePaymentOrder order = orders.findById(orderId)
                .orElseThrow(() -> new ApiException(ErrorCode.ONLINE_ORDER_NOT_FOUND));
        access.ensureInScope(order.getSocietyId(), ErrorCode.ONLINE_ORDER_NOT_FOUND);
        boolean visible = order.getUserId().equals(access.currentUserId())
                || (order.getFlatId() != null && access.isResidentOf(order.getFlatId()))
                || access.hasAnyPermission(order.getSocietyId(), Permission.BILL_VIEW, Permission.PARKING_LOG_VIEW);
        if (!visible) {
            throw new ApiException(ErrorCode.ONLINE_ORDER_NOT_FOUND);
        }
        return order;
    }

    private void event(OnlinePaymentOrder order, Source source, String detail) {
        OnlinePaymentOrderEvent event = new OnlinePaymentOrderEvent();
        event.setOrderId(order.getId());
        event.setSocietyId(order.getSocietyId());
        event.setStatus(order.getStatus().name());
        event.setSource(source);
        event.setDetail(detail == null ? null : truncate(detail, 300));
        event.setOccurredAt(clock.instant());
        orderEvents.save(event);
    }

    private void notifyOffice(OnlinePaymentOrder order, String title, String body) {
        Permission permission = order.getPurpose() == Purpose.MAINTENANCE_BILL
                ? Permission.BILL_PAYMENT_RECORD : Permission.PARKING_PAYMENT_RECORD;
        Set<UUID> office = new LinkedHashSet<>(access.userIdsWithPermission(order.getSocietyId(), permission));
        notifications.notifyUsers(office, order.getSocietyId(), NotificationType.GENERAL, title, body, null, null);
    }

    private static NotificationType notificationType(OnlinePaymentOrder order) {
        return order.getPurpose() == Purpose.MAINTENANCE_BILL ? NotificationType.MAINTENANCE_BILL : NotificationType.PARKING_UPDATE;
    }

    private static Notification.ReferenceType referenceType(OnlinePaymentOrder order) {
        return order.getPurpose() == Purpose.MAINTENANCE_BILL
                ? Notification.ReferenceType.MAINTENANCE_BILL : Notification.ReferenceType.PARKING_PAYMENT;
    }

    private List<OnlinePaymentDtos.OrderEvent> history(OnlinePaymentOrder order) {
        return orderEvents.findByOrderIdOrderByOccurredAtAsc(order.getId()).stream()
                .map(e -> new OnlinePaymentDtos.OrderEvent(e.getStatus(), e.getSource().name(), e.getDetail(), e.getOccurredAt()))
                .toList();
    }

    private OrderResponse response(OnlinePaymentOrder o, boolean withCheckout, boolean confirming) {
        return response(o, withCheckout, confirming, List.of());
    }

    private OrderResponse response(OnlinePaymentOrder o, boolean withCheckout, boolean confirming,
                                   List<OnlinePaymentDtos.OrderEvent> history) {
        OnlinePaymentDtos.Checkout checkout = null;
        if (withCheckout && o.getStatus() == Status.CREATED && gateway instanceof RazorpayGateway razorpay) {
            User payer = users.findById(o.getUserId()).orElse(null);
            OnlinePaymentDtos.Prefill prefill = payer == null ? null : new OnlinePaymentDtos.Prefill(payer.getName(),
                    payer.getCountryCode() + payer.getMobile(), payer.getEmail());
            checkout = new OnlinePaymentDtos.Checkout(razorpay.client().keyId(), o.getProviderOrderId(), o.amountSubunits(),
                    o.getCurrency(), properties.merchantName(), o.getDescription(), prefill);
        }
        return new OrderResponse(o.getId(), o.getPurpose(), o.getTargetId(), o.getDescription(),
                Money.of(o.getAmount(), o.getCurrency()), o.getStatus(), o.getSettlement(), confirming, o.getProvider(),
                o.getProviderOrderId(), o.getProviderPaymentId(), o.getMethod(), o.getFailureReason(), o.getCreatedAt(),
                o.getPaidAt(), o.getRefundedAmount() == null ? null : Money.of(o.getRefundedAmount(), o.getCurrency()),
                o.getRefundedAt(), checkout, history == null ? List.of() : new ArrayList<>(history));
    }

    private static RazorpayClient.Payment paymentOf(JsonNode n) {
        return new RazorpayClient.Payment(text(n.path("id")), text(n.path("order_id")), text(n.path("status")),
                n.path("amount").asLong(), text(n.path("currency")), text(n.path("method")), text(n.path("error_code")),
                text(n.path("error_description")));
    }

    private static String text(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull() ? null : node.asString();
    }

    static String rupees(BigDecimal amount) {
        java.text.NumberFormat format = java.text.NumberFormat.getNumberInstance(java.util.Locale.forLanguageTag("en-IN"));
        format.setMinimumFractionDigits(2);
        format.setMaximumFractionDigits(2);
        return "₹" + format.format(amount);
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
