package com.mygateapp.config;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Refuses to start with unsafe settings. Development conveniences (mock SMS, fixed OTP, log-only push, wildcard CORS)
 * are rejected when the {@code prod} profile is active, and weak JWT secrets are rejected everywhere.
 */
@Component
public class ProductionSafetyCheck implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(ProductionSafetyCheck.class);
    static final int MIN_SECRET_BYTES = 32;

    private final AppProperties properties;
    private final Environment environment;

    public ProductionSafetyCheck(AppProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @Override
    public void afterPropertiesSet() {
        if (properties.jwt().secret().getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("app.jwt.secret (JWT_SECRET) must be at least " + MIN_SECRET_BYTES + " bytes long");
        }
        checkTestNumbers(properties.otp());
        checkBypass(properties.otp());
        boolean production = Arrays.asList(environment.getActiveProfiles()).contains("prod");
        if (!production) {
            if (StringUtils.hasText(properties.otp().fixedCode())) {
                log.warn("Fixed development OTP is enabled. Never use this configuration in production.");
            }
            return;
        }
        if ("mock".equalsIgnoreCase(properties.sms().provider())) {
            throw new IllegalStateException("The mock SMS provider cannot be used with the prod profile (set SMS_PROVIDER)");
        }
        if (StringUtils.hasText(properties.otp().fixedCode())) {
            throw new IllegalStateException("A fixed OTP cannot be configured with the prod profile");
        }
        if ("log".equalsIgnoreCase(properties.push().provider())) {
            log.warn("Push provider is 'log': push notifications will NOT be delivered. Configure FIREBASE_CREDENTIALS_PATH.");
        }
        List<String> origins = properties.cors().allowedOrigins();
        if (origins != null && origins.stream().anyMatch(o -> o.contains("*"))) {
            throw new IllegalStateException("Wildcard CORS origins are not allowed with the prod profile");
        }
    }

    /**
     * OTP_BYPASS_ENABLED=true lets every number sign in with OTP_BYPASS_CODE and sends no SMS. Allowed in every profile
     * (it is how demo and staging servers are opened up), but only with a proper code, and always logged loudly.
     */
    static void checkBypass(AppProperties.Otp otp) {
        if (!otp.bypassEnabled()) {
            return;
        }
        if (otp.bypassCode() == null || !otp.bypassCode().matches("\\d{" + otp.length() + "}")) {
            throw new IllegalStateException("OTP_BYPASS_ENABLED=true needs OTP_BYPASS_CODE of exactly " + otp.length() + " digits");
        }
        log.warn("OTP BYPASS IS ON (OTP_BYPASS_ENABLED=true): no SMS is sent and anyone who knows OTP_BYPASS_CODE can sign "
                + "in as ANY user, including admins. Set OTP_BYPASS_ENABLED=false to restore normal OTP.");
    }

    private static final int MAX_TEST_NUMBERS = 10;

    /** Demo numbers log in with a known code, so keep the list short and well-formed, and say so at every start. */
    private static void checkTestNumbers(AppProperties.Otp otp) {
        List<String> numbers = otp.testNumbers() == null ? List.of()
                : otp.testNumbers().stream().map(n -> n.replaceAll("[\\s-]", "")).filter(StringUtils::hasText).toList();
        boolean hasCode = StringUtils.hasText(otp.testCode());
        if (numbers.isEmpty() && !hasCode) {
            return;
        }
        if (numbers.isEmpty() || !hasCode) {
            throw new IllegalStateException("Set both OTP_TEST_NUMBERS and OTP_TEST_CODE, or neither");
        }
        if (!otp.testCode().matches("\\d{" + otp.length() + "}")) {
            throw new IllegalStateException("OTP_TEST_CODE must be exactly " + otp.length() + " digits");
        }
        if (numbers.size() > MAX_TEST_NUMBERS) {
            throw new IllegalStateException("OTP_TEST_NUMBERS allows at most " + MAX_TEST_NUMBERS + " numbers");
        }
        for (String n : numbers) {
            if (!n.matches("(\\+\\d{1,4})?\\d{6,15}")) {
                throw new IllegalStateException("OTP_TEST_NUMBERS entry is not a phone number: " + mask(n));
            }
        }
        log.warn("Fixed-OTP test numbers are enabled ({}): anyone who knows one of these numbers can sign in as it. "
                + "Remove OTP_TEST_NUMBERS once real SMS works.", numbers.stream().map(ProductionSafetyCheck::mask).toList());
    }

    private static String mask(String n) {
        return n.length() <= 4 ? "****" : "*".repeat(n.length() - 4) + n.substring(n.length() - 4);
    }
}
