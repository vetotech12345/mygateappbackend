package com.mygateapp.auth.sms;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TwilioErrorTest {

    @Test
    void keepsTheTwilioCodeAndMasksPhoneNumbers() {
        String body = "{\"code\": 21608, \"message\": \"The number +919876542388 is unverified. Trial accounts cannot send"
                + " messages to unverified numbers.\", \"more_info\": \"https://www.twilio.com/docs/errors/21608\", \"status\": 400}";

        String text = SmsProviders.TwilioSmsSender.twilioError(body);

        assertThat(text).startsWith("code 21608: The number ").contains("is unverified");
        assertThat(text).contains("2388").doesNotContain("9876542388").doesNotContain("919876");
    }

    @Test
    void keepsSixDigitErrorCodesReadable() {
        String body = "{\"code\": 632006, \"message\": \"Invalid template name. Trial accounts can only use predefined SMS templates.\"}";
        assertThat(SmsProviders.TwilioSmsSender.twilioError(body))
                .isEqualTo("code 632006: Invalid template name. Trial accounts can only use predefined SMS templates.");
    }

    @Test
    void handlesEscapedQuotesAndMissingFields() {
        assertThat(SmsProviders.TwilioSmsSender.twilioError("{\"code\":21211,\"message\":\"Invalid \\\"To\\\" number\"}"))
                .isEqualTo("code 21211: Invalid \\\"To\\\" number");
        assertThat(SmsProviders.TwilioSmsSender.twilioError("<html>bad gateway</html>")).isEqualTo("no code");
        assertThat(SmsProviders.TwilioSmsSender.twilioError("")).isEqualTo("(empty response)");
    }
}
