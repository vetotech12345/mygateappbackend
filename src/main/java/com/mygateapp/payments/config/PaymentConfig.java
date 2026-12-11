package com.mygateapp.payments.config;

import com.mygateapp.parkingpayment.service.OnlinePaymentGateway;
import com.mygateapp.payments.gateway.RazorpayClient;
import com.mygateapp.payments.gateway.RazorpayGateway;
import java.util.Arrays;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

/**
 * Chooses the online payment gateway. {@code PAYMENT_PROVIDER=razorpay} needs {@code RAZORPAY_KEY_ID},
 * {@code RAZORPAY_KEY_SECRET} and {@code RAZORPAY_WEBHOOK_SECRET}; live keys additionally need
 * {@code PAYMENTS_LIVE_CONFIRMED=true}. Otherwise online payment is off and the app offers only offline methods.
 */
@Configuration
public class PaymentConfig {

    private static final Logger log = LoggerFactory.getLogger(PaymentConfig.class);

    @Bean
    @ConditionalOnProperty(prefix = "app.payments", name = "provider", havingValue = "razorpay")
    RazorpayClient razorpayClient(PaymentProperties properties, Environment environment) {
        PaymentProperties.Razorpay razorpay = properties.razorpay();
        if (!StringUtils.hasText(razorpay.keyId()) || !StringUtils.hasText(razorpay.keySecret())
                || !StringUtils.hasText(razorpay.webhookSecret())) {
            throw new IllegalStateException(
                    "PAYMENT_PROVIDER=razorpay requires RAZORPAY_KEY_ID, RAZORPAY_KEY_SECRET and RAZORPAY_WEBHOOK_SECRET");
        }
        if (!razorpay.testMode() && !razorpay.liveMode()) {
            throw new IllegalStateException("RAZORPAY_KEY_ID must start with rzp_test_ or rzp_live_");
        }
        if (razorpay.liveMode() && !properties.liveConfirmed()) {
            throw new IllegalStateException("Live Razorpay keys are configured but PAYMENTS_LIVE_CONFIRMED is not true. "
                    + "Confirm the merchant onboarding and the settlement to societies first.");
        }
        if (Arrays.asList(environment.getActiveProfiles()).contains("prod") && razorpay.testMode()) {
            log.warn("Online payments use Razorpay TEST keys: no real money moves.");
        }
        log.info("Online payments: Razorpay ({} mode)", razorpay.liveMode() ? "LIVE" : "test");
        return new RazorpayClient(razorpay);
    }

    @Bean
    OnlinePaymentGateway onlinePaymentGateway(PaymentProperties properties, ObjectProvider<RazorpayClient> razorpay) {
        RazorpayClient client = razorpay.getIfAvailable();
        if (client != null) {
            return new RazorpayGateway(client);
        }
        if (!"none".equalsIgnoreCase(properties.provider())) {
            throw new IllegalStateException("Unknown PAYMENT_PROVIDER: " + properties.provider() + " (none | razorpay)");
        }
        log.info("Online payments: off (PAYMENT_PROVIDER=none). Residents pay at the gate or the society office.");
        return new OnlinePaymentGateway.Disabled();
    }
}
