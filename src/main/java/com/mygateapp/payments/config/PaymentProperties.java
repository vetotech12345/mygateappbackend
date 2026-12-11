package com.mygateapp.payments.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Online payments ({@code app.payments.*}). One platform Razorpay account collects every payment; settlement to the
 * societies happens outside the app. Keys only come from the environment ({@code RAZORPAY_*}).
 *
 * @param provider       {@code none} (default: online payment off) or {@code razorpay}
 * @param merchantName   name shown in the checkout
 * @param orderTtl       how long an unpaid checkout stays open before it is closed
 * @param liveConfirmed  live keys ({@code rzp_live_...}) are refused until this is true: confirm the merchant
 *                       onboarding and the settlement arrangement with the societies first
 */
@Validated
@ConfigurationProperties(prefix = "app.payments")
public record PaymentProperties(
        @NotBlank String provider,
        @NotBlank String merchantName,
        @NotNull Duration orderTtl,
        boolean liveConfirmed,
        @Valid @NotNull Razorpay razorpay) {

    public record Razorpay(String keyId, String keySecret, String webhookSecret, @NotBlank String baseUrl) {

        public boolean testMode() {
            return keyId != null && keyId.startsWith("rzp_test_");
        }

        public boolean liveMode() {
            return keyId != null && keyId.startsWith("rzp_live_");
        }
    }

    public boolean razorpayEnabled() {
        return "razorpay".equalsIgnoreCase(provider);
    }
}
