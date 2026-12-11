package com.mygateapp.auth.sms;

import com.mygateapp.common.MobileNumbers;
import com.mygateapp.config.AppProperties;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Fast2SMS bulk API ({@code POST /dev/bulkV2}), Indian numbers only.
 *
 * <ul>
 *   <li>{@code SMS_ROUTE=dlt} (default, needed for a branded sender): {@code SMS_SENDER_ID} = approved DLT header,
 *       {@code SMS_TEMPLATE_ID} = the message id Fast2SMS shows for the DLT template. The template's variables are
 *       filled with the code and the validity in minutes, in that order ({@code {#var#}} {@code {#var#}}).</li>
 *   <li>{@code SMS_ROUTE=otp}: Fast2SMS's own OTP template; no DLT registration of your own, generic sender.</li>
 * </ul>
 * {@code SMS_API_KEY} = Fast2SMS authorization key. Fast2SMS answers {@code {"return":true|false, "message":...}}.
 */
final class Fast2SmsSender implements SmsSender {

    private static final Logger log = LoggerFactory.getLogger(Fast2SmsSender.class);
    static final String DEFAULT_BASE_URL = "https://www.fast2sms.com";

    private final RestClient client;
    private final AppProperties.Sms config;
    private final boolean dltRoute;

    Fast2SmsSender(AppProperties.Sms config, RestClient.Builder builder) {
        this.config = config;
        this.dltRoute = !"otp".equalsIgnoreCase(config.route());
        this.client = builder
                .baseUrl(SmsProviders.baseUrlOr(config, DEFAULT_BASE_URL))
                .defaultHeader("authorization", config.apiKey())
                .build();
    }

    @Override
    public void sendOtp(String countryCode, String mobile, String code, long validMinutes) {
        if (!MobileNumbers.DEFAULT_COUNTRY_CODE.equals(countryCode)) {
            log.error("SMS delivery via Fast2SMS refused for {}: only +91 numbers are supported", MobileNumbers.mask(mobile));
            throw new ApiException(ErrorCode.OTP_DELIVERY_FAILED);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        if (dltRoute) {
            body.put("route", "dlt");
            body.put("sender_id", config.senderId());
            body.put("message", config.templateId());
            body.put("variables_values", code + "|" + validMinutes);
        } else {
            body.put("route", "otp");
            body.put("variables_values", code);
        }
        body.put("flash", 0);
        body.put("numbers", mobile);
        String response;
        try {
            response = client.post()
                    .uri("/dev/bulkV2")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException e) {
            log.error("SMS delivery via Fast2SMS failed for {}: HTTP {} {}", MobileNumbers.mask(mobile),
                    e.getStatusCode().value(), SmsProviders.describe(e.getResponseBodyAsString(), "status_code", "message"));
            throw new ApiException(ErrorCode.OTP_DELIVERY_FAILED);
        } catch (RestClientException e) {
            log.error("SMS delivery via Fast2SMS failed for {}: {}", MobileNumbers.mask(mobile), e.getClass().getSimpleName());
            throw new ApiException(ErrorCode.OTP_DELIVERY_FAILED);
        }
        if (!accepted(response)) {
            log.error("SMS delivery via Fast2SMS refused for {}: {}", MobileNumbers.mask(mobile),
                    SmsProviders.describe(response, "status_code", "message"));
            throw new ApiException(ErrorCode.OTP_DELIVERY_FAILED);
        }
    }

    /** True for {@code {"return": true, ...}}. */
    static boolean accepted(String body) {
        return "true".equalsIgnoreCase(SmsProviders.jsonField(body, "return"));
    }

    @Override
    public String name() {
        return "fast2sms";
    }
}
