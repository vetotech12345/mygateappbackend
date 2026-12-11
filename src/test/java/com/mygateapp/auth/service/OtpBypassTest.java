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

/** OTP_BYPASS_ENABLED: on = every number gets OTP_BYPASS_CODE and no SMS; off = normal OTP. */
class OtpBypassTest {

    private static final String SECRET = "unit-test-secret-unit-test-secret-0001";

    private static AppProperties properties(boolean bypass, String bypassCode) {
        return new AppProperties(
                new AppProperties.Jwt(SECRET, "test", Duration.ofMinutes(15), Duration.ofDays(30)),
                new AppProperties.Otp(6, Duration.ofMinutes(5), 5, Duration.ofSeconds(30), 5, 30, null,
                        List.of("9097592388"), "111111", bypass, bypassCode),
                new AppProperties.Sms("twilio", "acc", "key", "sender", "https://api.twilio.com", null, null),
                new AppProperties.Push("log", null, 5),
                new AppProperties.Cors(List.of("https://admin.example.com")),
                new AppProperties.RateLimit(true, 240),
                new AppProperties.Files("x", DataSize.ofMegabytes(5), Duration.ofHours(1), null),
                new AppProperties.Idempotency(Duration.ofHours(24)));
    }

    private record Fixture(OtpService otp, SmsSender sms, HashOperations<String, Object, Object> hashes) {
    }

    @SuppressWarnings("unchecked")
    private static Fixture fixture(AppProperties properties) {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        HashOperations<String, Object, Object> hashes = mock(HashOperations.class);
        when(redis.opsForHash()).thenReturn(hashes);
        when(redis.opsForValue()).thenReturn(mock(ValueOperations.class));
        RateLimiter limiter = mock(RateLimiter.class);
        when(limiter.tryAcquire(anyString(), anyInt(), any(Duration.class))).thenReturn(true);
        SmsSender sms = mock(SmsSender.class);
        return new Fixture(new OtpService(redis, limiter, sms, properties), sms, hashes);
    }

    @SuppressWarnings("unchecked")
    private static String storedHash(Fixture f, OtpService.Challenge challenge) {
        ArgumentCaptor<Map<Object, Object>> saved = ArgumentCaptor.forClass(Map.class);
        verify(f.hashes()).putAll(eq("otp:req:" + challenge.requestId()), saved.capture());
        return (String) saved.getValue().get("hash");
    }

    private static String hashOf(OtpService.Challenge challenge, String code) {
        return Hashing.hmacSha256Hex(Hashing.deriveKey(SECRET, "otp"), challenge.requestId() + ":" + code);
    }

    @Test
    void bypassOnGivesEveryNumberTheBypassCodeAndSendsNoSms() {
        Fixture f = fixture(properties(true, "246810"));

        OtpService.Challenge challenge = f.otp().issue("+91", "9876543210");

        verify(f.sms(), never()).sendOtp(anyString(), anyString(), anyString(), anyLong());
        assertThat(storedHash(f, challenge)).isEqualTo(hashOf(challenge, "246810"));
    }

    @Test
    void bypassOnAlsoOverridesTheTestNumbersCode() {
        Fixture f = fixture(properties(true, "246810"));

        OtpService.Challenge challenge = f.otp().issue("+91", "9097592388");

        assertThat(storedHash(f, challenge)).isEqualTo(hashOf(challenge, "246810"));
    }

    @Test
    void bypassOffSendsARandomCodeBySms() {
        Fixture f = fixture(properties(false, "246810"));

        OtpService.Challenge challenge = f.otp().issue("+91", "9876543210");

        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(f.sms()).sendOtp(eq("+91"), eq("9876543210"), code.capture(), eq(5L));
        assertThat(storedHash(f, challenge)).isEqualTo(hashOf(challenge, code.getValue()));
        assertThat(f.otp().bypassEnabled()).isFalse();
    }

    private static MockEnvironment prod() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");
        return environment;
    }

    @Test
    void bypassNeedsAWellFormedCode() {
        assertThatThrownBy(() -> new ProductionSafetyCheck(properties(true, null), prod()).afterPropertiesSet())
                .hasMessageContaining("OTP_BYPASS_CODE");
        assertThatThrownBy(() -> new ProductionSafetyCheck(properties(true, "12ab56"), prod()).afterPropertiesSet())
                .hasMessageContaining("exactly 6 digits");
        assertThatCode(() -> new ProductionSafetyCheck(properties(true, "246810"), prod()).afterPropertiesSet())
                .doesNotThrowAnyException();
        assertThatCode(() -> new ProductionSafetyCheck(properties(false, null), prod()).afterPropertiesSet())
                .doesNotThrowAnyException();
    }
}
