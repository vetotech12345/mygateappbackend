package com.mygateapp.payments.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.payments.config.PaymentProperties;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Razorpay REST calls and signature checks (vectors computed independently with Node's crypto module). */
class RazorpayClientTest {

    private static final PaymentProperties.Razorpay CONFIG = new PaymentProperties.Razorpay(
            "rzp_test_abc", "test_secret_123", "webhook_secret_456", "https://rzp.example");

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final RazorpayClient client = new RazorpayClient(CONFIG, builder);

    @Test
    void createsAnOrderWithBasicAuthAndTheServerAmount() {
        server.expect(requestTo("https://rzp.example/v1/orders"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Basic " + Base64.getEncoder()
                        .encodeToString("rzp_test_abc:test_secret_123".getBytes(StandardCharsets.UTF_8))))
                .andExpect(content().json("""
                        {"amount":425000,"currency":"INR","receipt":"SG-1","notes":{"purpose":"MAINTENANCE_BILL"}}
                        """, JsonCompareMode.STRICT))
                .andRespond(withSuccess("""
                        {"id":"order_IT1","entity":"order","amount":425000,"currency":"INR","status":"created"}
                        """, MediaType.APPLICATION_JSON));

        assertThat(client.createOrder(425000, "INR", "SG-1", Map.of("purpose", "MAINTENANCE_BILL"))).isEqualTo("order_IT1");
        server.verify();
    }

    @Test
    void readsAPaymentAndAllPaymentsOfAnOrder() {
        server.expect(requestTo("https://rzp.example/v1/payments/pay_1")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"id":"pay_1","entity":"payment","amount":100,"currency":"INR","status":"captured",
                         "order_id":"order_1","method":"upi","error_code":null,"error_description":null}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://rzp.example/v1/orders/order_1/payments")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"entity":"collection","count":2,"items":[
                          {"id":"pay_0","amount":100,"currency":"INR","status":"failed","order_id":"order_1",
                           "error_code":"BAD_REQUEST_ERROR","error_description":"Payment declined"},
                          {"id":"pay_1","amount":100,"currency":"INR","status":"authorized","order_id":"order_1"}]}
                        """, MediaType.APPLICATION_JSON));

        RazorpayClient.Payment payment = client.fetchPayment("pay_1");
        assertThat(payment.captured()).isTrue();
        assertThat(payment.orderId()).isEqualTo("order_1");
        assertThat(payment.amount()).isEqualTo(100);
        assertThat(payment.errorCode()).isNull();

        List<RazorpayClient.Payment> payments = client.fetchOrderPayments("order_1");
        assertThat(payments).hasSize(2);
        assertThat(payments.get(0).failed()).isTrue();
        assertThat(payments.get(0).errorDescription()).isEqualTo("Payment declined");
        assertThat(payments.get(1).authorized()).isTrue();
        server.verify();
    }

    @Test
    void capturesAndRefunds() {
        server.expect(requestTo("https://rzp.example/v1/payments/pay_1/capture")).andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"amount\":100,\"currency\":\"INR\"}", JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"id\":\"pay_1\",\"status\":\"captured\",\"amount\":100,\"order_id\":\"order_1\"}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://rzp.example/v1/payments/pay_1/refund")).andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"amount\":100,\"notes\":{\"reason\":\"Paid twice\"}}", JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"id\":\"rfnd_1\",\"payment_id\":\"pay_1\",\"status\":\"pending\",\"amount\":100}",
                        MediaType.APPLICATION_JSON));

        assertThat(client.capture("pay_1", 100, "INR").captured()).isTrue();
        RazorpayClient.Refund refund = client.refund("pay_1", 100, Map.of("reason", "Paid twice"));
        assertThat(refund.id()).isEqualTo("rfnd_1");
        assertThat(refund.status()).isEqualTo("pending");
        server.verify();
    }

    @Test
    void providerErrorsAndOutagesBecomeOneErrorCode() {
        server.expect(requestTo("https://rzp.example/v1/payments/pay_1/capture"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON).body("""
                        {"error":{"code":"BAD_REQUEST_ERROR","description":"This payment has already been captured"}}
                        """));
        server.expect(requestTo("https://rzp.example/v1/orders"))
                .andRespond(withSuccess("{\"entity\":\"order\"}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.capture("pay_1", 100, "INR"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.PAYMENT_PROVIDER_ERROR));
        // An answer without an order id is an error too.
        assertThatThrownBy(() -> client.createOrder(100, "INR", "SG-2", Map.of()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.PAYMENT_PROVIDER_ERROR));
        assertThat(RazorpayClient.errorOf("{\"error\":{\"code\":\"X\",\"description\":\"Y\"}}")).isEqualTo("X: Y");
        assertThat(RazorpayClient.errorOf("<html>")).isEqualTo("(unreadable error)");
    }

    @Test
    void checksCheckoutAndWebhookSignatures() {
        String checkout = "786b00c7dff826ce06da31247e6221d916483339013f60d7a60d61371cf1d307";
        assertThat(client.checkoutSignatureValid("order_IEIaMR65cu6nz3", "pay_IH4NVgf4Dreq1l", checkout)).isTrue();
        assertThat(client.checkoutSignatureValid("order_IEIaMR65cu6nz3", "pay_IH4NVgf4Dreq1l", checkout.toUpperCase())).isTrue();
        assertThat(client.checkoutSignatureValid("order_other", "pay_IH4NVgf4Dreq1l", checkout)).isFalse();
        assertThat(client.checkoutSignatureValid("order_IEIaMR65cu6nz3", "pay_IH4NVgf4Dreq1l", null)).isFalse();

        byte[] body = "{\"event\":\"payment.captured\"}".getBytes(StandardCharsets.UTF_8);
        String webhook = "2f69a2b7b4ffb4f5bb72dac3b4e6a69210a6fde5917a8d204e0cb4ef8de67139";
        assertThat(client.webhookSignatureValid(body, webhook)).isTrue();
        assertThat(client.webhookSignatureValid("{\"event\":\"payment.failed\"}".getBytes(StandardCharsets.UTF_8), webhook))
                .isFalse();
        assertThat(client.webhookSignatureValid(body, null)).isFalse();
        // The checkout key secret does not sign webhooks.
        assertThat(client.webhookSignatureValid(body, RazorpayClient.webhookSignature("test_secret_123", body))).isFalse();
    }
}
