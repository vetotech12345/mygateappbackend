package com.mygateapp.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.common.Hashing;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.parking.ParkingTestSupport;
import com.mygateapp.payments.gateway.RazorpayClient;
import com.mygateapp.payments.service.OnlinePaymentService;
import com.mygateapp.support.MutableClock;
import com.mygateapp.support.World;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/**
 * Online payments with Razorpay (test keys, provider API mocked; nothing leaves the machine). Signatures are real:
 * checkout results and webhooks are signed here with the configured secrets, as Razorpay would.
 */
@TestPropertySource(properties = {
        "app.payments.provider=razorpay",
        "app.payments.razorpay.key-id=" + OnlinePaymentIT.KEY_ID,
        "app.payments.razorpay.key-secret=" + OnlinePaymentIT.KEY_SECRET,
        "app.payments.razorpay.webhook-secret=" + OnlinePaymentIT.WEBHOOK_SECRET,
        // Any call that was not stubbed fails fast instead of reaching the internet.
        "app.payments.razorpay.base-url=http://127.0.0.1:9"})
class OnlinePaymentIT extends ParkingTestSupport {

    static final String KEY_ID = "rzp_test_SafeGateIT";
    static final String KEY_SECRET = "it-key-secret";
    static final String WEBHOOK_SECRET = "it-webhook-secret";
    static final String ORDERS = "/api/v1/payments/online/orders";
    static final String WEBHOOK = "/api/v1/payments/razorpay/webhook";
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @MockitoSpyBean
    RazorpayClient razorpay;

    @Autowired
    OnlinePaymentService service;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    World w;
    String token;
    int periods;

    @BeforeEach
    void setUp() throws Exception {
        w = worlds().build("Online Pay Society");
        token = w.resident101Token();
        // Razorpay creates a new order id for every order; nothing was paid on an order until a test says so.
        doAnswer(invocation -> "order_" + suffix()).when(razorpay).createOrder(anyLong(), anyString(), anyString(), anyMap());
        doReturn(List.of()).when(razorpay).fetchOrderPayments(anyString());
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    @Test
    void residentPaysABillOnlineAndOnlyAVerifiedPaymentCounts() throws Exception {
        String billId = bill(w.flat101(), "4250");
        JsonNode availability = sendOk("GET", "/api/v1/payments/online/availability", null, token);
        assertThat(availability.get("available").asBoolean()).isTrue();
        assertThat(availability.get("testMode").asBoolean()).isTrue();

        JsonNode order = createOrder("MAINTENANCE_BILL", billId);
        String url = ORDERS + "/" + text(order, "id");
        String providerOrderId = text(order, "providerOrderId");
        assertThat(text(order, "status")).isEqualTo("CREATED");
        assertThat(text(order, "amount.amount")).isEqualTo("4250.00");
        assertThat(text(order, "checkout.keyId")).isEqualTo(KEY_ID);
        assertThat(text(order, "checkout.orderId")).isEqualTo(providerOrderId);
        assertThat(order.get("checkout").get("amount").asLong()).as("paise, set by the server").isEqualTo(425000);
        assertThat(text(order, "checkout.name")).isEqualTo("SafeGate");
        assertThat(text(order, "checkout.prefill.contact")).endsWith(w.resident101Mobile());
        Mockito.verify(razorpay).createOrder(eq(425000L), eq("INR"), anyString(), anyMap());

        // Pressing Pay again reuses the open checkout: no second provider order, no double charge.
        assertThat(text(createOrder("MAINTENANCE_BILL", billId), "id")).isEqualTo(text(order, "id"));
        Mockito.verify(razorpay, times(1)).createOrder(anyLong(), anyString(), anyString(), anyMap());

        // Only a resident of the flat pays its bill; nobody else sees the checkout.
        send("POST", ORDERS, Map.of("purpose", "MAINTENANCE_BILL", "targetId", billId), w.resident102Token())
                .andExpect(status().isForbidden());
        send("POST", ORDERS, Map.of("purpose", "MAINTENANCE_BILL", "targetId", billId), w.guardToken())
                .andExpect(status().isForbidden());
        send("GET", url, null, w.resident102Token()).andExpect(status().isNotFound());

        // A forged "success" is refused and nothing is paid.
        String paymentId = "pay_" + suffix();
        send("POST", url + "/verify", Map.of("providerPaymentId", paymentId, "providerOrderId", providerOrderId,
                "signature", "0".repeat(64)), token)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PAYMENT_SIGNATURE_INVALID"));
        send("POST", url + "/verify", Map.of("providerPaymentId", paymentId, "providerOrderId", "order_other",
                "signature", signature("order_other", paymentId)), token)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PAYMENT_SIGNATURE_INVALID"));
        assertThat(billStatus(billId)).isEqualTo("UNPAID");
        Mockito.verify(razorpay, never()).fetchPayment(anyString());

        // A valid signature: the payment is still fetched from Razorpay before anything counts.
        doReturn(payment(paymentId, providerOrderId, "captured", 425000)).when(razorpay).fetchPayment(paymentId);
        Map<String, String> result = Map.of("providerPaymentId", paymentId, "providerOrderId", providerOrderId,
                "signature", signature(providerOrderId, paymentId));
        JsonNode paid = sendOk("POST", url + "/verify", result, token);
        assertThat(text(paid, "status")).isEqualTo("PAID");
        assertThat(text(paid, "settlement")).isEqualTo("APPLIED");
        assertThat(paid.get("confirming").asBoolean()).isFalse();
        assertThat(text(paid, "providerPaymentId")).isEqualTo(paymentId);
        assertThat(text(paid, "method")).isEqualTo("upi");
        assertThat(paid.get("checkout").isNull()).isTrue();

        JsonNode bill = sendOk("GET", "/api/v1/maintenance-bills/" + billId, null, token);
        assertThat(text(bill, "status")).isEqualTo("PAID");
        assertThat(bill.get("payments")).hasSize(1);
        assertThat(text(bill.get("payments").get(0), "method")).isEqualTo("ONLINE");
        assertThat(text(bill.get("payments").get(0), "reference")).isEqualTo(paymentId);
        // V23: the verified payment has a receipt made out to the resident who paid.
        JsonNode receipt = sendOk("GET", "/api/v1/maintenance-bills/receipts/"
                + text(bill.get("payments").get(0), "receiptId"), null, token);
        assertThat(text(receipt, "payerName")).isEqualTo("Aarav Mehta");
        assertThat(receipt.get("receivedBy").isNull()).isTrue();
        assertThat(text(receipt, "amount.amount")).isEqualTo("4250.00");
        assertThat(text(receipt, "balanceAfter.amount")).isEqualTo("0.00");
        assertThat(text(receipt, "receiptNumber")).isEqualTo(text(bill.get("payments").get(0), "receiptNumber"));

        // Verifying again, or the webhook arriving afterwards, changes nothing.
        assertThat(text(sendOk("POST", url + "/verify", result, token), "status")).isEqualTo("PAID");
        webhook("evt_" + suffix(), paymentEvent("payment.captured", paymentId, providerOrderId, 425000, "captured"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("ALREADY_APPLIED"));
        assertThat(sendOk("GET", "/api/v1/maintenance-bills/" + billId, null, token).get("payments")).hasSize(1);
        send("POST", ORDERS, Map.of("purpose", "MAINTENANCE_BILL", "targetId", billId), token)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("BILL_SETTLED"));

        // History for the payer (with the steps) and for the office; not the society list for residents.
        assertThat(ids(sendOk("GET", ORDERS, null, token))).contains(text(order, "id"));
        JsonNode detail = sendOk("GET", url, null, token);
        assertThat(detail.get("history").valueStream().map(e -> e.get("source").asString())).contains("APP", "CHECKOUT");
        assertThat(ids(sendOk("GET", ORDERS + "?society=true", null, w.adminToken()))).containsExactly(text(order, "id"));
        send("GET", ORDERS + "?society=true", null, token).andExpect(status().isForbidden());
        assertThat(notificationTitles(token)).contains("Payment received");
        assertThat(auditActions()).contains("ONLINE_PAYMENT_SIGNATURE_INVALID", "ONLINE_PAYMENT_RECEIVED");
    }

    @Test
    void paymentsAreConfirmedLaterByRefreshWebhookOrTheReconciliationJob() throws Exception {
        // 1. Razorpay is unreachable when the app hands back the result: "confirming", then a refresh confirms it.
        String first = bill(w.flat101(), "1000");
        JsonNode order = createOrder("MAINTENANCE_BILL", first);
        String orderId = text(order, "providerOrderId");
        String paymentId = "pay_" + suffix();
        doThrow(new ApiException(ErrorCode.PAYMENT_PROVIDER_ERROR)).when(razorpay).fetchPayment(paymentId);
        JsonNode confirming = sendOk("POST", ORDERS + "/" + text(order, "id") + "/verify", Map.of("providerPaymentId",
                paymentId, "providerOrderId", orderId, "signature", signature(orderId, paymentId)), token);
        assertThat(text(confirming, "status")).isEqualTo("CREATED");
        assertThat(confirming.get("confirming").asBoolean()).isTrue();
        assertThat(billStatus(first)).isEqualTo("UNPAID");
        doReturn(List.of(payment(paymentId, orderId, "captured", 100000))).when(razorpay).fetchOrderPayments(orderId);
        JsonNode refreshed = sendOk("GET", ORDERS + "/" + text(order, "id") + "?refresh=true", null, token);
        assertThat(text(refreshed, "status")).isEqualTo("PAID");
        assertThat(billStatus(first)).isEqualTo("PAID");
        assertThat(verifiedBy(text(order, "id"))).isEqualTo("RECONCILIATION");

        // 2. The app never reports back: the signed webhook confirms it, once.
        String second = bill(w.flat101(), "1200.50");
        JsonNode order2 = createOrder("MAINTENANCE_BILL", second);
        String orderId2 = text(order2, "providerOrderId");
        String paymentId2 = "pay_" + suffix();
        Map<String, Object> captured = paymentEvent("payment.captured", paymentId2, orderId2, 120050, "captured");
        webhook("evt_" + suffix(), captured, "not-the-webhook-secret")
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("PAYMENT_WEBHOOK_REJECTED"));
        mvc.perform(post(WEBHOOK).contentType(MediaType.APPLICATION_JSON).content(json(captured)))
                .andExpect(status().isUnauthorized());
        assertThat(billStatus(second)).isEqualTo("UNPAID");
        String eventId = "evt_" + suffix();
        webhook(eventId, captured).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("APPLIED"));
        webhook(eventId, captured).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("DUPLICATE"));
        assertThat(billStatus(second)).isEqualTo("PAID");
        assertThat(verifiedBy(text(order2, "id"))).isEqualTo("WEBHOOK");
        // The app's late result just reads the confirmed state.
        JsonNode late = sendOk("POST", ORDERS + "/" + text(order2, "id") + "/verify", Map.of("providerPaymentId",
                paymentId2, "providerOrderId", orderId2, "signature", signature(orderId2, paymentId2)), token);
        assertThat(text(late, "status")).isEqualTo("PAID");
        Mockito.verify(razorpay, never()).fetchPayment(paymentId2);

        // 3. A failed attempt keeps the checkout open for a retry; the retry's result is found by the job.
        String third = bill(w.flat101(), "800");
        JsonNode order3 = createOrder("MAINTENANCE_BILL", third);
        String orderId3 = text(order3, "providerOrderId");
        webhook("evt_" + suffix(), paymentEvent("payment.failed", "pay_" + suffix(), orderId3, 80000, "failed"))
                .andExpect(jsonPath("$.outcome").value("ATTEMPT_FAILED"));
        JsonNode open = sendOk("GET", ORDERS + "/" + text(order3, "id"), null, token);
        assertThat(text(open, "status")).isEqualTo("CREATED");
        assertThat(text(open, "failureReason")).isEqualTo("Payment was declined by the bank");
        assertThat(open.get("checkout").isNull()).as("can retry").isFalse();
        doReturn(List.of(payment("pay_" + suffix(), orderId3, "captured", 80000))).when(razorpay).fetchOrderPayments(orderId3);
        clock.advance(Duration.ofMinutes(3));
        assertThat(service.reconcileOpenOrders()).isPositive();
        assertThat(orderStatus(text(order3, "id"))).isEqualTo("PAID");
        assertThat(verifiedBy(text(order3, "id"))).isEqualTo("RECONCILIATION");
        assertThat(billStatus(third)).isEqualTo("PAID");
    }

    @Test
    void moneyForABillSettledMeanwhileIsKeptForTheOfficeToRefund() throws Exception {
        String billId = bill(w.flat101(), "3000");
        JsonNode order = createOrder("MAINTENANCE_BILL", billId);
        String url = ORDERS + "/" + text(order, "id");
        String providerOrderId = text(order, "providerOrderId");
        // Meanwhile the office records the whole bill as paid in cash.
        sendOk("POST", "/api/v1/maintenance-bills/" + billId + "/payments", Map.of("amount", "3000", "method", "CASH"),
                w.adminToken());

        String paymentId = "pay_" + suffix();
        webhook("evt_" + suffix(), paymentEvent("payment.captured", paymentId, providerOrderId, 300000, "captured"))
                .andExpect(jsonPath("$.outcome").value("NEEDS_REFUND"));
        JsonNode kept = sendOk("GET", url, null, token);
        assertThat(text(kept, "status")).isEqualTo("PAID");
        assertThat(text(kept, "settlement")).isEqualTo("NEEDS_REFUND");
        JsonNode bill = sendOk("GET", "/api/v1/maintenance-bills/" + billId, null, w.adminToken());
        assertThat(bill.get("payments")).as("only the cash payment").hasSize(1);
        assertThat(ids(sendOk("GET", ORDERS + "?society=true&settlement=NEEDS_REFUND", null, w.adminToken())))
                .containsExactly(text(order, "id"));
        assertThat(notificationTitles(w.adminToken())).contains("Online payment to refund");

        send("POST", url + "/refund", Map.of("reason", "Paid in cash"), token).andExpect(status().isForbidden());
        send("POST", url + "/refund", Map.of("reason", "Paid in cash"), w.guardToken()).andExpect(status().isForbidden());
        String refundId = "rfnd_" + suffix();
        doReturn(new RazorpayClient.Refund(refundId, paymentId, "pending", 300000))
                .when(razorpay).refund(eq(paymentId), eq(300000L), anyMap());
        JsonNode refunding = sendOk("POST", url + "/refund", Map.of("reason", "Paid in cash at the office"), w.adminToken());
        assertThat(text(refunding, "status")).isEqualTo("REFUND_PENDING");
        send("POST", url + "/refund", Map.of("reason", "Again"), w.adminToken()).andExpect(status().isConflict());
        Mockito.verify(razorpay, times(1)).refund(anyString(), anyLong(), anyMap());

        webhook("evt_" + suffix(), refundEvent("refund.processed", refundId, paymentId, 300000))
                .andExpect(jsonPath("$.outcome").value("REFUND_PROCESSED"));
        JsonNode refunded = sendOk("GET", url, null, token);
        assertThat(text(refunded, "status")).isEqualTo("REFUNDED");
        assertThat(text(refunded, "refundedAmount.amount")).isEqualTo("3000.00");
        assertThat(notificationTitles(token)).contains("Refund processed");
        assertThat(auditActions()).contains("ONLINE_PAYMENT_RECEIVED", "ONLINE_PAYMENT_REFUND_REQUESTED");
    }

    @Test
    void aPendingParkingPaymentPaidOnlineActivatesThePermit() throws Exception {
        putSettings(w, Map.of("paidParkingEnabled", true));
        assertThat(sendOk("GET", "/api/v1/societies/" + w.societyId() + "/parking/settings", null, w.adminToken())
                .get("onlinePaymentEnabled").asBoolean()).isTrue();
        UUID paidArea = area(w, "P", "PAID", "CAR");
        slot(w, paidArea, "P-01", "CAR");
        String monthly = sendOk("POST", "/api/v1/parking/rates", Map.of("code", "RES-MONTHLY", "name", "Resident monthly",
                "appliesTo", "RESIDENT", "billingUnit", "MONTHLY", "amount", "1500.00"), w.adminToken()).get("id").asString();
        UUID vehicle = approvedVehicle(w, token, w.flat101(), "MH12OP0001");
        String requestId = sendOk("POST", "/api/v1/parking/requests", Map.of("type", "PAID_PERMIT", "flatId", w.flat101(),
                "vehicleId", vehicle, "rateId", monthly), token).get("id").asString();
        sendOk("POST", "/api/v1/parking/requests/" + requestId + "/approve", Map.of(), w.adminToken());
        String parkingPaymentId = sendOk("GET", "/api/v1/parking/payments", null, token).get("content").get(0)
                .get("id").asString();
        assertThat(text(verify(w.guardToken(), "MH12OP0001"), "decision")).isEqualTo("DENIED");

        JsonNode order = createOrder("PARKING_PAYMENT", parkingPaymentId);
        assertThat(text(order, "amount.amount")).isEqualTo("1500.00");
        send("POST", ORDERS, Map.of("purpose", "PARKING_PAYMENT", "targetId", parkingPaymentId), w.resident102Token())
                .andExpect(status().isNotFound());

        // The payment is only authorized: the server captures it before it counts.
        String providerOrderId = text(order, "providerOrderId");
        String paymentId = "pay_" + suffix();
        doReturn(payment(paymentId, providerOrderId, "authorized", 150000)).when(razorpay).fetchPayment(paymentId);
        doReturn(payment(paymentId, providerOrderId, "captured", 150000)).when(razorpay).capture(paymentId, 150000L, "INR");
        JsonNode paid = sendOk("POST", ORDERS + "/" + text(order, "id") + "/verify", Map.of("providerPaymentId", paymentId,
                "providerOrderId", providerOrderId, "signature", signature(providerOrderId, paymentId)), token);
        assertThat(text(paid, "status")).isEqualTo("PAID");
        assertThat(text(paid, "settlement")).isEqualTo("APPLIED");
        Mockito.verify(razorpay).capture(paymentId, 150000L, "INR");

        JsonNode parkingPayment = sendOk("GET", "/api/v1/parking/payments/" + parkingPaymentId, null, token);
        assertThat(text(parkingPayment, "status")).isEqualTo("PAID");
        assertThat(text(parkingPayment, "method")).isEqualTo("ONLINE");
        assertThat(text(parkingPayment, "reference")).isEqualTo(paymentId);
        assertThat(text(parkingPayment, "receipt.payerName")).isNotNull();
        assertThat(text(verify(w.guardToken(), "MH12OP0001"), "decision")).isEqualTo("ALLOWED");
        send("POST", ORDERS, Map.of("purpose", "PARKING_PAYMENT", "targetId", parkingPaymentId), token)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOTHING_TO_PAY"));
    }

    @Test
    void closedChangedFailedAndAbandonedCheckouts() throws Exception {
        // Closed by the payer: one last check with Razorpay, then cancelled.
        String billId = bill(w.flat101(), "1000");
        JsonNode first = createOrder("MAINTENANCE_BILL", billId);
        JsonNode cancelled = sendOk("POST", ORDERS + "/" + text(first, "id") + "/cancel", Map.of("reason", "DISMISSED"), token);
        assertThat(text(cancelled, "status")).isEqualTo("CANCELLED");
        Mockito.verify(razorpay).fetchOrderPayments(text(first, "providerOrderId"));
        assertThat(billStatus(billId)).isEqualTo("UNPAID");

        // The office took part of it in cash: the next checkout charges only the balance and replaces the open one.
        JsonNode second = createOrder("MAINTENANCE_BILL", billId);
        assertThat(text(second, "id")).isNotEqualTo(text(first, "id"));
        sendOk("POST", "/api/v1/maintenance-bills/" + billId + "/payments", Map.of("amount", "400", "method", "CASH"),
                w.adminToken());
        JsonNode third = createOrder("MAINTENANCE_BILL", billId);
        assertThat(text(third, "amount.amount")).isEqualTo("600.00");
        assertThat(third.get("checkout").get("amount").asLong()).isEqualTo(60000);
        assertThat(orderStatus(text(second, "id"))).isEqualTo("CANCELLED");

        // The app reports a failure: closed as FAILED with the provider's reason.
        JsonNode failed = sendOk("POST", ORDERS + "/" + text(third, "id") + "/cancel",
                Map.of("reason", "FAILED", "code", "BAD_REQUEST_ERROR", "description", "Card declined"), token);
        assertThat(text(failed, "status")).isEqualTo("FAILED");
        assertThat(text(failed, "failureReason")).isEqualTo("Card declined");

        // An abandoned checkout expires after a last check with Razorpay.
        JsonNode abandoned = createOrder("MAINTENANCE_BILL", billId);
        clock.advance(Duration.ofDays(2).plusMinutes(5));
        service.reconcileOpenOrders();
        assertThat(orderStatus(text(abandoned, "id"))).isEqualTo("EXPIRED");
        assertThat(billStatus(billId)).isEqualTo("PARTIALLY_PAID");
    }

    // ---------------------------------------------------------------- helpers

    private String bill(UUID flatId, String amount) throws Exception {
        LocalDate today = clock.instant().atZone(IST).toLocalDate();
        LocalDate period = today.withDayOfMonth(1).minusMonths(periods++);
        return sendOk("POST", "/api/v1/maintenance-bills", Map.of("flatId", flatId, "period", period.toString(),
                "dueDate", today.plusDays(10).toString(), "lines", List.of(Map.of("label", "Maintenance", "amount", amount))),
                w.adminToken()).get("id").asString();
    }

    private String billStatus(String billId) throws Exception {
        return text(sendOk("GET", "/api/v1/maintenance-bills/" + billId, null, w.adminToken()), "status");
    }

    private JsonNode createOrder(String purpose, String targetId) throws Exception {
        return sendOk("POST", ORDERS, Map.of("purpose", purpose, "targetId", targetId), token);
    }

    private String orderStatus(String orderId) {
        return jdbc.queryForObject("SELECT status FROM online_payment_orders WHERE id = ?", String.class,
                UUID.fromString(orderId));
    }

    private String verifiedBy(String orderId) {
        return jdbc.queryForObject("SELECT verified_by FROM online_payment_orders WHERE id = ?", String.class,
                UUID.fromString(orderId));
    }

    private List<String> auditActions() {
        return jdbc.queryForList("SELECT action FROM audit_logs WHERE society_id = ?", String.class, w.societyId());
    }

    private List<String> notificationTitles(String accessToken) throws Exception {
        return sendOk("GET", "/api/v1/notifications?size=50", null, accessToken).get("content").valueStream()
                .map(n -> n.get("title").asString()).toList();
    }

    private static List<String> ids(JsonNode page) {
        return page.get("content").valueStream().map(o -> o.get("id").asString()).toList();
    }

    private static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 14);
    }

    private static String signature(String orderId, String paymentId) {
        return Hashing.hmacSha256Hex(KEY_SECRET.getBytes(StandardCharsets.UTF_8), orderId + "|" + paymentId);
    }

    private static RazorpayClient.Payment payment(String id, String orderId, String status, long amount) {
        return new RazorpayClient.Payment(id, orderId, status, amount, "INR", "upi", null, null);
    }

    private static Map<String, Object> paymentEvent(String event, String paymentId, String orderId, long amount,
                                                    String status) {
        Map<String, Object> entity = new LinkedHashMap<>();
        entity.put("id", paymentId);
        entity.put("entity", "payment");
        entity.put("amount", amount);
        entity.put("currency", "INR");
        entity.put("status", status);
        entity.put("order_id", orderId);
        entity.put("method", "upi");
        if ("failed".equals(status)) {
            entity.put("error_code", "BAD_REQUEST_ERROR");
            entity.put("error_description", "Payment was declined by the bank");
        }
        return Map.of("entity", "event", "event", event, "payload", Map.of("payment", Map.of("entity", entity)));
    }

    private static Map<String, Object> refundEvent(String event, String refundId, String paymentId, long amount) {
        Map<String, Object> refund = Map.of("id", refundId, "entity", "refund", "amount", amount, "currency", "INR",
                "payment_id", paymentId, "status", event.substring("refund.".length()));
        return Map.of("entity", "event", "event", event, "payload", Map.of("refund", Map.of("entity", refund)));
    }

    private ResultActions webhook(String eventId, Map<String, Object> event) throws Exception {
        return webhook(eventId, event, WEBHOOK_SECRET);
    }

    private ResultActions webhook(String eventId, Map<String, Object> event, String secret) throws Exception {
        byte[] body = objectMapper.writeValueAsBytes(event);
        MockHttpServletRequestBuilder request = post(WEBHOOK).contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-Razorpay-Signature", RazorpayClient.webhookSignature(secret, body));
        if (eventId != null) {
            request.header("X-Razorpay-Event-Id", eventId);
        }
        return mvc.perform(request);
    }
}
