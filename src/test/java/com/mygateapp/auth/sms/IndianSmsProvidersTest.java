package com.mygateapp.auth.sms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.mygateapp.config.AppProperties;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.util.unit.DataSize;
import org.springframework.web.client.RestClient;

/** MSG91 and Fast2SMS: request shape (DLT template, variables, headers) and how their answers are read. */
class IndianSmsProvidersTest {

    private static AppProperties.Sms sms(String provider, String senderId, String templateId, String route) {
        return new AppProperties.Sms(provider, null, "secret-key", senderId, null, templateId, route);
    }

    private static AppProperties withSms(AppProperties.Sms sms) {
        return new AppProperties(
                new AppProperties.Jwt("test-only-jwt-secret-for-automated-tests-000000001", "mygateapp",
                        Duration.ofMinutes(15), Duration.ofDays(30)),
                new AppProperties.Otp(6, Duration.ofMinutes(5), 5, Duration.ofSeconds(30), 5, 30, null, null, null, false, null),
                sms,
                new AppProperties.Push("log", null, 5),
                new AppProperties.Cors(List.of()),
                new AppProperties.RateLimit(true, 240),
                new AppProperties.Files("./data", DataSize.ofMegabytes(5), Duration.ofHours(1), null),
                new AppProperties.Idempotency(Duration.ofHours(24)));
    }

    // ------------------------------------------------------------------ MSG91

    @Test
    void msg91SendsTheCodeThroughTheConfiguredFlowTemplate() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://control.msg91.com/api/v5/flow"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("authkey", "secret-key"))
                .andExpect(content().json("""
                        {"template_id":"tmpl-1","sender":"SFGATE","short_url":"0",
                         "recipients":[{"mobiles":"919876543210","otp":"482913","minutes":"5"}]}
                        """, org.springframework.test.json.JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"type\":\"success\",\"message\":\"3763646c\"}", MediaType.APPLICATION_JSON));

        new Msg91SmsSender(sms("msg91", "SFGATE", "tmpl-1", null), builder).sendOtp("+91", "9876543210", "482913", 5);

        server.verify();
    }

    @Test
    void msg91ErrorsAnsweredWithHttp200AreStillFailures() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://control.msg91.com/api/v5/flow"))
                .andRespond(withSuccess("{\"type\":\"error\",\"message\":\"Invalid template\"}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> new Msg91SmsSender(sms("msg91", null, "tmpl-1", null), builder)
                .sendOtp("+91", "9876543210", "482913", 5))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.OTP_DELIVERY_FAILED));
    }

    @Test
    void msg91HttpErrorsBecomeDeliveryFailures() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://control.msg91.com/api/v5/flow"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("{\"type\":\"error\",\"message\":\"Unauthorized\"}"));

        assertThatThrownBy(() -> new Msg91SmsSender(sms("msg91", null, "tmpl-1", null), builder)
                .sendOtp("+91", "9876543210", "482913", 5))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.OTP_DELIVERY_FAILED));
    }

    // --------------------------------------------------------------- Fast2SMS

    @Test
    void fast2smsDltRouteFillsTheTemplateVariablesInOrder() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://www.fast2sms.com/dev/bulkV2"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("authorization", "secret-key"))
                .andExpect(content().json("""
                        {"route":"dlt","sender_id":"SFGATE","message":"171234","variables_values":"482913|5",
                         "flash":0,"numbers":"9876543210"}
                        """, org.springframework.test.json.JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"return\":true,\"request_id\":\"abc\",\"message\":[\"SMS sent successfully.\"]}",
                        MediaType.APPLICATION_JSON));

        new Fast2SmsSender(sms("fast2sms", "SFGATE", "171234", "dlt"), builder).sendOtp("+91", "9876543210", "482913", 5);

        server.verify();
    }

    @Test
    void fast2smsOtpRouteNeedsNoTemplate() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://www.fast2sms.com/dev/bulkV2"))
                .andExpect(content().json("{\"route\":\"otp\",\"variables_values\":\"482913\",\"flash\":0,\"numbers\":\"9876543210\"}",
                        org.springframework.test.json.JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"return\":true}", MediaType.APPLICATION_JSON));

        new Fast2SmsSender(sms("fast2sms", null, null, "otp"), builder).sendOtp("+91", "9876543210", "482913", 5);

        server.verify();
    }

    @Test
    void fast2smsRefusalsAndForeignNumbersFail() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://www.fast2sms.com/dev/bulkV2"))
                .andRespond(withSuccess("{\"return\":false,\"status_code\":412,\"message\":\"Invalid Authentication\"}",
                        MediaType.APPLICATION_JSON));
        Fast2SmsSender sender = new Fast2SmsSender(sms("fast2sms", "SFGATE", "171234", "dlt"), builder);

        assertThatThrownBy(() -> sender.sendOtp("+91", "9876543210", "482913", 5)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> sender.sendOtp("+44", "7700900123", "482913", 5)).isInstanceOf(ApiException.class);
    }

    // ------------------------------------------------------------ selection

    @Test
    void providersRefuseToStartWithoutTheirSettings() {
        SmsProviders providers = new SmsProviders();
        assertThatThrownBy(() -> providers.smsSender(withSms(sms("msg91", null, null, null))))
                .hasMessageContaining("SMS_TEMPLATE_ID");
        assertThatThrownBy(() -> providers.smsSender(withSms(sms("fast2sms", null, "171234", "dlt"))))
                .hasMessageContaining("SMS_SENDER_ID");
        assertThatCode(() -> providers.smsSender(withSms(sms("fast2sms", null, null, "otp")))).doesNotThrowAnyException();
        assertThat(providers.smsSender(withSms(sms("msg91", null, "tmpl-1", null))).name()).isEqualTo("msg91");
        assertThat(providers.smsSender(withSms(sms("FAST2SMS", "SFGATE", "171234", null))).name()).isEqualTo("fast2sms");
    }

    @Test
    void errorDescriptionsMaskPhoneNumbers() {
        assertThat(SmsProviders.describe("{\"type\":\"error\",\"message\":\"Mobile 919876543210 is blocked\"}", "type", "message"))
                .isEqualTo("type error: Mobile ********3210 is blocked");
        assertThat(SmsProviders.describe("<html>502</html>", "type", "message")).isEqualTo("no type");
        assertThat(SmsProviders.describe(null, "type", "message")).isEqualTo("(empty response)");
    }
}
