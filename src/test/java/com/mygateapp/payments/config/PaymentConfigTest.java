package com.mygateapp.payments.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.mygateapp.parkingpayment.service.OnlinePaymentGateway;
import com.mygateapp.payments.gateway.RazorpayClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Online payment stays off unless Razorpay is fully configured; live keys need an explicit confirmation. */
class PaymentConfigTest {

    @EnableConfigurationProperties(PaymentProperties.class)
    static class Properties {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Properties.class, PaymentConfig.class)
            .withPropertyValues("app.payments.merchant-name=SafeGate", "app.payments.order-ttl=P2D",
                    "app.payments.razorpay.base-url=https://api.razorpay.com");

    private static final String[] TEST_KEYS = {"app.payments.provider=razorpay",
            "app.payments.razorpay.key-id=rzp_test_123", "app.payments.razorpay.key-secret=secret",
            "app.payments.razorpay.webhook-secret=whsec"};

    @Test
    void offUnlessConfigured() {
        runner.withPropertyValues("app.payments.provider=none").run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(RazorpayClient.class);
            assertThat(context.getBean(OnlinePaymentGateway.class).isAvailable()).isFalse();
        });
    }

    @Test
    void razorpayWithTestKeys() {
        runner.withPropertyValues(TEST_KEYS).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(RazorpayClient.class);
            OnlinePaymentGateway gateway = context.getBean(OnlinePaymentGateway.class);
            assertThat(gateway.isAvailable()).isTrue();
            assertThat(gateway.providerName()).isEqualTo("razorpay");
        });
    }

    @Test
    void refusesIncompleteOrUnknownSettings() {
        runner.withPropertyValues("app.payments.provider=razorpay", "app.payments.razorpay.key-id=rzp_test_123")
                .run(context -> assertThat(context).hasFailed().getFailure().hasStackTraceContaining("RAZORPAY_KEY_SECRET"));
        runner.withPropertyValues(TEST_KEYS).withPropertyValues("app.payments.razorpay.key-id=key_123")
                .run(context -> assertThat(context).hasFailed().getFailure().hasStackTraceContaining("rzp_test_"));
        runner.withPropertyValues("app.payments.provider=paypal")
                .run(context -> assertThat(context).hasFailed().getFailure().hasStackTraceContaining("Unknown PAYMENT_PROVIDER"));
    }

    @Test
    void liveKeysNeedAnExplicitConfirmation() {
        runner.withPropertyValues(TEST_KEYS).withPropertyValues("app.payments.razorpay.key-id=rzp_live_123")
                .run(context -> assertThat(context).hasFailed().getFailure().hasStackTraceContaining("PAYMENTS_LIVE_CONFIRMED"));
        runner.withPropertyValues(TEST_KEYS)
                .withPropertyValues("app.payments.razorpay.key-id=rzp_live_123", "app.payments.live-confirmed=true")
                .run(context -> assertThat(context.getBean(OnlinePaymentGateway.class).isAvailable()).isTrue());
    }
}
