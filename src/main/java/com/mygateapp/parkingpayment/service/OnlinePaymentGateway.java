package com.mygateapp.parkingpayment.service;

/**
 * Integration point for an online payment provider. {@code com.mygateapp.payments.config.PaymentConfig} picks
 * Razorpay when it is configured ({@code PAYMENT_PROVIDER=razorpay}), else {@link Disabled}, and the parking
 * settings report it as {@code onlinePaymentEnabled}. Payments are confirmed only after server-side verification
 * with the provider ({@code com.mygateapp.payments.service.OnlinePaymentService}), never from a client callback.
 */
public interface OnlinePaymentGateway {

    boolean isAvailable();

    String providerName();

    class Disabled implements OnlinePaymentGateway {

        @Override
        public boolean isAvailable() {
            return false;
        }

        @Override
        public String providerName() {
            return "none";
        }
    }
}
