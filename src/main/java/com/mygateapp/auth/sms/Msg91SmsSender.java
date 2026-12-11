package com.mygateapp.auth.sms;

import com.mygateapp.common.MobileNumbers;
import com.mygateapp.config.AppProperties;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * MSG91 Flow API ({@code POST /api/v5/flow}). The OTP is generated and verified by this server; MSG91 only delivers
 * it through a DLT-approved template. The template (created in the MSG91 panel and linked to the DLT template id and
 * sender header there) must contain the variable {@code ##otp##} and may contain {@code ##minutes##}.
 *
 * <p>Configuration: {@code SMS_API_KEY} = MSG91 auth key, {@code SMS_TEMPLATE_ID} = MSG91 template id. The sender
 * id (DLT header) is part of the MSG91 template; {@code SMS_SENDER_ID} is sent too when set, for older flows.
 * MSG91 answers {@code {"type":"success"|"error","message":...}}, often with HTTP 200 for errors, so the body decides.
 */
final class Msg91SmsSender implements SmsSender {

    private static final Logger log = LoggerFactory.getLogger(Msg91SmsSender.class);
    static final String DEFAULT_BASE_URL = "https://control.msg91.com";

    private final RestClient client;
    private final AppProperties.Sms config;

    Msg91SmsSender(AppProperties.Sms config, RestClient.Builder builder) {
        this.config = config;
        this.client = builder
                .baseUrl(SmsProviders.baseUrlOr(config, DEFAULT_BASE_URL))
                .defaultHeader("authkey", config.apiKey())
                .build();
    }

    @Override
    public void sendOtp(String countryCode, String mobile, String code, long validMinutes) {
        Map<String, Object> recipient = new LinkedHashMap<>();
        recipient.put("mobiles", countryCode.replace("+", "") + mobile);
        recipient.put("otp", code);
        recipient.put("minutes", String.valueOf(validMinutes));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("template_id", config.templateId());
        if (config.senderId() != null && !config.senderId().isBlank()) {
            body.put("sender", config.senderId());
        }
        body.put("short_url", "0");
        body.put("recipients", List.of(recipient));
        String response;
        try {
            response = client.post()
                    .uri("/api/v5/flow")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException e) {
            log.error("SMS delivery via MSG91 failed for {}: HTTP {} {}", MobileNumbers.mask(mobile),
                    e.getStatusCode().value(), SmsProviders.describe(e.getResponseBodyAsString(), "type", "message"));
            throw new ApiException(ErrorCode.OTP_DELIVERY_FAILED);
        } catch (RestClientException e) {
            log.error("SMS delivery via MSG91 failed for {}: {}", MobileNumbers.mask(mobile), e.getClass().getSimpleName());
            throw new ApiException(ErrorCode.OTP_DELIVERY_FAILED);
        }
        if (!accepted(response)) {
            log.error("SMS delivery via MSG91 refused for {}: {}", MobileNumbers.mask(mobile),
                    SmsProviders.describe(response, "type", "message"));
            throw new ApiException(ErrorCode.OTP_DELIVERY_FAILED);
        }
    }

    /** True for {@code {"type":"success", ...}}. */
    static boolean accepted(String body) {
        return "success".equalsIgnoreCase(SmsProviders.jsonField(body, "type"));
    }

    @Override
    public String name() {
        return "msg91";
    }
}
