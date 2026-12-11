package com.mygateapp.payments.gateway;

import com.mygateapp.parkingpayment.service.OnlinePaymentGateway;

/** Online payment is available: Razorpay keys are configured. */
public class RazorpayGateway implements OnlinePaymentGateway {

    private final RazorpayClient client;

    public RazorpayGateway(RazorpayClient client) {
        this.client = client;
    }

    public RazorpayClient client() {
        return client;
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public String providerName() {
        return "razorpay";
    }
}
