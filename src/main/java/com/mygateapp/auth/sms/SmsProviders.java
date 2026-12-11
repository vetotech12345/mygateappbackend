package com.mygateapp.auth.sms;

import com.mygateapp.common.MobileNumbers;
import com.mygateapp.config.AppProperties;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Chooses the SMS provider from {@code app.sms.provider} (SMS_PROVIDER): {@code msg91} or {@code fast2sms} (India, DLT
 * templates), {@code twilio}, {@code mock} (dev/test only) or {@code none}. Credentials come only from the environment.
 */
@Configuration
public class SmsProviders {

    private static final Logger log = LoggerFactory.getLogger(SmsProviders.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** An OTP request waits for the provider, so keep the user's wait bounded. */
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    static final Duration READ_TIMEOUT = Duration.ofSeconds(10);

    @Bean
    SmsSender smsSender(AppProperties properties) {
        AppProperties.Sms sms = properties.sms();
        return switch (sms.provider().toLowerCase()) {
            case "msg91" -> {
                requireSettings("SMS_PROVIDER=msg91 requires SMS_API_KEY (auth key) and SMS_TEMPLATE_ID",
                        sms.apiKey(), sms.templateId());
                log.info("SMS provider: MSG91 (template {})", sms.templateId());
                yield new Msg91SmsSender(sms, restClient());
            }
            case "fast2sms" -> {
                if ("otp".equalsIgnoreCase(sms.route())) {
                    requireSettings("SMS_PROVIDER=fast2sms with SMS_ROUTE=otp requires SMS_API_KEY", sms.apiKey());
                } else {
                    requireSettings("SMS_PROVIDER=fast2sms requires SMS_API_KEY, SMS_SENDER_ID (DLT header) and "
                            + "SMS_TEMPLATE_ID (DLT message id), or SMS_ROUTE=otp", sms.apiKey(), sms.senderId(), sms.templateId());
                }
                log.info("SMS provider: Fast2SMS (route {})", "otp".equalsIgnoreCase(sms.route()) ? "otp" : "dlt");
                yield new Fast2SmsSender(sms, restClient());
            }
            case "mock" -> {
                log.warn("SMS provider: MOCK (development only). OTPs are not delivered; use the configured fixed OTP.");
                yield new MockSmsSender();
            }
            case "twilio" -> {
                if (!StringUtils.hasText(sms.accountId()) || !StringUtils.hasText(sms.apiKey())
                        || !StringUtils.hasText(sms.senderId())) {
                    throw new IllegalStateException("SMS_PROVIDER=twilio requires SMS_ACCOUNT_ID, SMS_API_KEY and SMS_SENDER_ID");
                }
                yield new TwilioSmsSender(sms, restClient());
            }
            case "none" -> {
                log.error("No SMS provider configured (SMS_PROVIDER=none): OTP login will fail until one is configured.");
                yield new DisabledSmsSender();
            }
            default -> throw new IllegalStateException("Unknown SMS_PROVIDER: " + sms.provider());
        };
    }

    private static void requireSettings(String message, String... values) {
        for (String value : values) {
            if (!StringUtils.hasText(value)) {
                throw new IllegalStateException(message);
            }
        }
    }

    /** RestClient with bounded connect/read timeouts (the JDK default waits forever). */
    static RestClient.Builder restClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT);
        factory.setReadTimeout(READ_TIMEOUT);
        return RestClient.builder().requestFactory(factory);
    }

    static String baseUrlOr(AppProperties.Sms sms, String defaultUrl) {
        return StringUtils.hasText(sms.baseUrl()) ? sms.baseUrl() : defaultUrl;
    }

    /** A top-level field of a JSON body as text, or null when the body is not JSON or lacks it. */
    static String jsonField(String body, String field) {
        if (!StringUtils.hasText(body)) {
            return null;
        }
        try {
            JsonNode node = JSON.readTree(body);
            JsonNode value = node == null ? null : node.get(field);
            if (value == null || value.isNull()) {
                return null;
            }
            return value.isValueNode() ? value.asString() : value.toString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static final Pattern LONG_DIGITS = Pattern.compile("\\+?\\d{7,}");

    /**
     * "{codeField} {code}: {message}" of a provider answer, for the log. Every run of 7+ digits (phone numbers, codes)
     * is masked down to its last 4 digits; capped at 300 characters.
     */
    static String describe(String body, String codeField, String messageField) {
        if (!StringUtils.hasText(body)) {
            return "(empty response)";
        }
        String code = jsonField(body, codeField);
        String message = jsonField(body, messageField);
        String text = (code != null ? codeField + " " + code : "no " + codeField) + (message != null ? ": " + message : "");
        text = LONG_DIGITS.matcher(text).replaceAll(m -> {
            String d = m.group();
            return Matcher.quoteReplacement("*".repeat(Math.max(0, d.length() - 4)) + d.substring(d.length() - 4));
        });
        return text.length() > 300 ? text.substring(0, 300) : text;
    }

    /** DEVELOPMENT ONLY. Pretends to send; the code is NOT logged. Rejected in the prod profile. */
    static final class MockSmsSender implements SmsSender {

        @Override
        public void sendOtp(String countryCode, String mobile, String code, long validMinutes) {
            log.info("[sms:mock] OTP issued for {} {} (code not logged; use the configured development OTP)",
                    countryCode, MobileNumbers.mask(mobile));
        }

        @Override
        public String name() {
            return "mock";
        }
    }

    static final class DisabledSmsSender implements SmsSender {

        @Override
        public void sendOtp(String countryCode, String mobile, String code, long validMinutes) {
            throw new ApiException(ErrorCode.OTP_DELIVERY_FAILED);
        }

        @Override
        public String name() {
            return "none";
        }
    }

    /** Twilio Programmable Messaging REST API. Untested against the live service in this repository. */
    static final class TwilioSmsSender implements SmsSender {

        private final RestClient client;
        private final AppProperties.Sms config;

        TwilioSmsSender(AppProperties.Sms config, RestClient.Builder builder) {
            this.config = config;
            String credentials = Base64.getEncoder().encodeToString(
                    (config.accountId() + ":" + config.apiKey()).getBytes(StandardCharsets.UTF_8));
            this.client = builder
                    .baseUrl(baseUrlOr(config, "https://api.twilio.com"))
                    .defaultHeader("Authorization", "Basic " + credentials)
                    .build();
        }

        @Override
        public void sendOtp(String countryCode, String mobile, String code, long validMinutes) {
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("To", countryCode + mobile);
            if (config.senderId().startsWith("MG")) {
                form.add("MessagingServiceSid", config.senderId());
            } else {
                form.add("From", config.senderId());
            }
            form.add("Body", "Your MyGateApp verification code is " + code + ". It expires in " + validMinutes
                    + " minutes. Do not share it with anyone.");
            try {
                client.post()
                        .uri("/2010-04-01/Accounts/{account}/Messages.json", config.accountId())
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body(form)
                        .retrieve()
                        .toBodilessEntity();
            } catch (RestClientResponseException e) {
                // Twilio answers errors with {"code": 21608, "message": "...", "more_info": "..."}; the code says why.
                log.error("SMS delivery via Twilio failed for {}: HTTP {} {}", MobileNumbers.mask(mobile),
                        e.getStatusCode().value(), twilioError(e.getResponseBodyAsString()));
                throw new ApiException(ErrorCode.OTP_DELIVERY_FAILED);
            } catch (RestClientException e) {
                log.error("SMS delivery via Twilio failed for {}: {}", MobileNumbers.mask(mobile), e.getClass().getSimpleName());
                throw new ApiException(ErrorCode.OTP_DELIVERY_FAILED);
            }
        }

        private static final Pattern TWILIO_CODE = Pattern.compile("\"code\"\\s*:\\s*(\\d+)");
        private static final Pattern TWILIO_MESSAGE = Pattern.compile("\"message\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
        private static final Pattern PHONE_DIGITS = Pattern.compile("\\+?\\d{6,}");

        /** "code 21608: The number +91******2388 is unverified..." with every long digit run masked. */
        static String twilioError(String body) {
            if (body == null || body.isBlank()) {
                return "(empty response)";
            }
            Matcher code = TWILIO_CODE.matcher(body);
            Matcher message = TWILIO_MESSAGE.matcher(body);
            // Only the message can contain a phone number; Twilio's error code (5-6 digits) must stay readable.
            String detail = message.find() ? PHONE_DIGITS.matcher(message.group(1)).replaceAll(m -> {
                String d = m.group();
                return Matcher.quoteReplacement("*".repeat(Math.max(0, d.length() - 4)) + d.substring(d.length() - 4));
            }) : null;
            String text = (code.find() ? "code " + code.group(1) : "no code") + (detail != null ? ": " + detail : "");
            return text.length() > 300 ? text.substring(0, 300) : text;
        }

        @Override
        public String name() {
            return "twilio";
        }
    }
}
