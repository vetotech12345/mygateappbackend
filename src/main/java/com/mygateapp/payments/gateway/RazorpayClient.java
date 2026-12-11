package com.mygateapp.payments.gateway;

import com.mygateapp.common.Hashing;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.payments.config.PaymentProperties;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Razorpay REST API ({@code https://api.razorpay.com/v1}): orders, payments, capture and refunds, plus the two
 * signature checks (checkout callback and webhook). Errors become {@link ErrorCode#PAYMENT_PROVIDER_ERROR}; the key
 * secret and full responses are never logged.
 */
public class RazorpayClient {

    private static final Logger log = LoggerFactory.getLogger(RazorpayClient.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** A Razorpay payment as far as this server needs it. {@code status}: created, authorized, captured, refunded, failed. */
    public record Payment(String id, String orderId, String status, long amount, String currency, String method,
                          String errorCode, String errorDescription) {

        public boolean captured() {
            return "captured".equals(status) || "refunded".equals(status);
        }

        public boolean authorized() {
            return "authorized".equals(status);
        }

        public boolean failed() {
            return "failed".equals(status);
        }

        static Payment of(JsonNode n) {
            return new Payment(text(n, "id"), text(n, "order_id"), text(n, "status"), n.path("amount").asLong(),
                    text(n, "currency"), text(n, "method"), text(n, "error_code"), text(n, "error_description"));
        }
    }

    public record Refund(String id, String paymentId, String status, long amount) {

        static Refund of(JsonNode n) {
            return new Refund(text(n, "id"), text(n, "payment_id"), text(n, "status"), n.path("amount").asLong());
        }
    }

    private final RestClient client;
    private final PaymentProperties.Razorpay config;

    public RazorpayClient(PaymentProperties.Razorpay config) {
        this(config, defaultBuilder());
    }

    public RazorpayClient(PaymentProperties.Razorpay config, RestClient.Builder builder) {
        this.config = config;
        String credentials = Base64.getEncoder().encodeToString(
                (config.keyId() + ":" + config.keySecret()).getBytes(StandardCharsets.UTF_8));
        this.client = builder.baseUrl(config.baseUrl())
                .defaultHeader("Authorization", "Basic " + credentials)
                .build();
    }

    private static RestClient.Builder defaultBuilder() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(15));
        return RestClient.builder().requestFactory(factory);
    }

    public String keyId() {
        return config.keyId();
    }

    /** Creates an order; returns the provider order id ({@code order_...}). */
    public String createOrder(long amountSubunits, String currency, String receipt, Map<String, String> notes) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("amount", amountSubunits);
        body.put("currency", currency);
        body.put("receipt", receipt);
        body.put("notes", notes);
        JsonNode order = call("create order", () -> client.post().uri("/v1/orders")
                .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(String.class));
        String id = text(order, "id");
        if (id == null) {
            throw new ApiException(ErrorCode.PAYMENT_PROVIDER_ERROR);
        }
        return id;
    }

    public Payment fetchPayment(String paymentId) {
        return Payment.of(call("fetch payment", () -> client.get().uri("/v1/payments/{id}", paymentId)
                .retrieve().body(String.class)));
    }

    public List<Payment> fetchOrderPayments(String orderId) {
        JsonNode page = call("fetch order payments", () -> client.get().uri("/v1/orders/{id}/payments", orderId)
                .retrieve().body(String.class));
        List<Payment> result = new ArrayList<>();
        page.path("items").forEach(n -> result.add(Payment.of(n)));
        return result;
    }

    /** Captures an authorized payment (needed when the account does not capture automatically). */
    public Payment capture(String paymentId, long amountSubunits, String currency) {
        return Payment.of(call("capture payment", () -> client.post().uri("/v1/payments/{id}/capture", paymentId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("amount", amountSubunits, "currency", currency)).retrieve().body(String.class)));
    }

    public Refund refund(String paymentId, long amountSubunits, Map<String, String> notes) {
        return Refund.of(call("refund payment", () -> client.post().uri("/v1/payments/{id}/refund", paymentId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("amount", amountSubunits, "notes", notes)).retrieve().body(String.class)));
    }

    // ------------------------------------------------------------- signatures

    /** Checkout callback: {@code razorpay_signature == HMAC_SHA256(order_id + "|" + payment_id, key_secret)}. */
    public boolean checkoutSignatureValid(String orderId, String paymentId, String signature) {
        if (orderId == null || paymentId == null || signature == null) {
            return false;
        }
        String expected = Hashing.hmacSha256Hex(config.keySecret().getBytes(StandardCharsets.UTF_8), orderId + "|" + paymentId);
        return Hashing.constantTimeEquals(expected, signature.trim().toLowerCase());
    }

    /** Webhook: {@code X-Razorpay-Signature == HMAC_SHA256(raw body, webhook_secret)}. */
    public boolean webhookSignatureValid(byte[] body, String signature) {
        if (config.webhookSecret() == null || config.webhookSecret().isBlank() || signature == null || body == null) {
            return false;
        }
        String expected = webhookSignature(config.webhookSecret(), body);
        return Hashing.constantTimeEquals(expected, signature.trim().toLowerCase());
    }

    public static String webhookSignature(String secret, byte[] body) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return java.util.HexFormat.of().formatHex(mac.doFinal(body));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static JsonNode parse(byte[] body) {
        return JSON.readTree(body);
    }

    // ---------------------------------------------------------------- helpers

    private interface Call {
        String run();
    }

    private static JsonNode call(String what, Call call) {
        try {
            String body = call.run();
            return body == null || body.isBlank() ? JSON.createObjectNode() : JSON.readTree(body);
        } catch (RestClientResponseException e) {
            log.error("Razorpay {} failed: HTTP {} {}", what, e.getStatusCode().value(), errorOf(e.getResponseBodyAsString()));
            throw new ApiException(ErrorCode.PAYMENT_PROVIDER_ERROR);
        } catch (RestClientException e) {
            log.error("Razorpay {} failed: {}", what, e.getClass().getSimpleName());
            throw new ApiException(ErrorCode.PAYMENT_PROVIDER_ERROR);
        } catch (RuntimeException e) {
            if (e instanceof ApiException api) {
                throw api;
            }
            log.error("Razorpay {} returned an unreadable answer: {}", what, e.getClass().getSimpleName());
            throw new ApiException(ErrorCode.PAYMENT_PROVIDER_ERROR);
        }
    }

    /** {"error":{"code":"BAD_REQUEST_ERROR","description":"..."}} → "BAD_REQUEST_ERROR: ..." (capped). */
    static String errorOf(String body) {
        try {
            JsonNode error = JSON.readTree(body).path("error");
            String text = text(error, "code") + ": " + text(error, "description");
            return text.length() > 200 ? text.substring(0, 200) : text;
        } catch (RuntimeException e) {
            return "(unreadable error)";
        }
    }

    static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }
}
