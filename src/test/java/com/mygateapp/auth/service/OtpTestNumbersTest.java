package com.mygateapp.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.mygateapp.auth.sms.SmsSender;
import com.mygateapp.common.Hashing;
import com.mygateapp.common.web.RateLimiter;
import com.mygateapp.config.AppProperties;
import com.mygateapp.config.ProductionSafetyCheck;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.util.unit.DataSize;

/** Demo/review numbers: fixed code, no SMS; every other number is unaffected. */
class OtpTestNumbersTest {

    private static final String SECRET = "unit-test-secret-unit-test-secret-0001";

    private static AppProperties properties(List<String> numbers, String code) {
        return new AppProperties(
                new AppProperties.Jwt(SECRET, "test", Duration.ofMinutes(15), Duration.ofDays(30)),
                new AppProperties.Otp(6, Duration.ofMinutes(5), 5, Duration.ofSeconds(30), 5, 30, null, numbers, code, false, null),
                new AppProperties.Sms("twilio", "acc", "key", "sender", "https://api.twilio.com", null, null),
                new AppProperties.Push("log", null, 5),
                new AppProperties.Cors(List.of("https://admin.example.com")),
                new AppProperties.RateLimit(true, 240),
                new AppProperties.Files("x", DataSize.ofMegabytes(5), Duration.ofHours(1), null),
                new AppProperties.Idempotency(Duration.ofHours(24)));
    }

    @SuppressWarnings("unchecked")
    private static Object[] service(AppProperties properties) {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        HashOperations<String, Object, Object> hashes = mock(HashOperations.class);
        when(redis.opsForHash()).thenReturn(hashes);
        when(redis.opsForValue()).thenReturn(mock(ValueOperations.class));
        RateLimiter limiter = mock(RateLimiter.class);
        when(limiter.tryAcquire(anyString(), anyInt(), any(Duration.class))).thenReturn(true);
        SmsSender sms = mock(SmsSender.class);
        return new Object[] {new OtpService(redis, limiter, sms, properties), sms, hashes};
    }

    @Test
    @SuppressWarnings("unchecked")
    void testNumberGetsTheFixedCodeAndNoSms() {
        Object[] s = service(properties(List.of("9097592388", " 81037-69392 "), "123456"));
        OtpService otp = (OtpService) s[0];
        SmsSender sms = (SmsSender) s[1];
        HashOperations<String, Object, Object> hashes = (HashOperations<String, Object, Object>) s[2];

        OtpService.Challenge challenge = otp.issue("+91", "9097592388");

        verify(sms, never()).sendOtp(anyString(), anyString(), anyString(), anyLong());
        ArgumentCaptor<Map<Object, Object>> saved = ArgumentCaptor.forClass(Map.class);
        verify(hashes).putAll(eq("otp:req:" + challenge.requestId()), saved.capture());
        assertThat(saved.getValue().get("hash")).isEqualTo(
                Hashing.hmacSha256Hex(Hashing.deriveKey(SECRET, "otp"), challenge.requestId() + ":123456"));
        assertThat(otp.isTestNumber("+91", "8103769392")).isTrue();
    }

    @Test
    void otherNumbersStillGetARandomCodeBySms() {
        Object[] s = service(properties(List.of("9097592388"), "123456"));
        OtpService otp = (OtpService) s[0];
        SmsSender sms = (SmsSender) s[1];

        otp.issue("+91", "9876543210");

        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(sms).sendOtp(eq("+91"), eq("9876543210"), code.capture(), eq(5L));
        assertThat(code.getValue()).matches("\\d{6}");
        assertThat(otp.isTestNumber("+44", "9097592388")).isFalse();
    }

    @Test
    void noCodeMeansNoTestNumbers() {
        OtpService otp = (OtpService) service(properties(List.of("9097592388"), null))[0];
        assertThat(otp.isTestNumber("+91", "9097592388")).isFalse();
    }

    private static MockEnvironment prod() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");
        return environment;
    }

    @Test
    void productionAcceptsAShortWellFormedList() {
        assertThatCode(() -> new ProductionSafetyCheck(
                properties(List.of("9097592388", "+918103769392"), "123456"), prod()).afterPropertiesSet())
                .doesNotThrowAnyException();
    }

    @Test
    void productionRejectsBrokenConfiguration() {
        assertThatThrownBy(() -> new ProductionSafetyCheck(properties(List.of("9097592388"), "12345"), prod()).afterPropertiesSet())
                .hasMessageContaining("exactly 6 digits");
        assertThatThrownBy(() -> new ProductionSafetyCheck(properties(List.of("9097592388"), null), prod()).afterPropertiesSet())
                .hasMessageContaining("both");
        assertThatThrownBy(() -> new ProductionSafetyCheck(properties(List.of("abc"), "123456"), prod()).afterPropertiesSet())
                .hasMessageContaining("not a phone number");
        assertThatThrownBy(() -> new ProductionSafetyCheck(
                properties(List.of("1111111111", "2222222222", "3333333333", "4444444444", "5555555555", "6666666666",
                        "7777777777", "8888888888", "9999999999", "9000000000", "9100000000"), "123456"), prod()).afterPropertiesSet())
                .hasMessageContaining("at most 10");
    }
}
