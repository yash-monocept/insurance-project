package com.insurance.insurancemgmt.authentication;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Locale;

/**
 * Settings for SMS delivery of OTP codes through Amazon SNS.
 *
 * <p>Disabled by default ({@code app.otp.sms.enabled=false}), so no SDK client
 * is created and no SMS is sent until it is explicitly enabled. Enabling SMS
 * only adds a second delivery channel: it does not create an independent phone
 * verification flow, because the same code still verifies both contacts.</p>
 *
 * <p>AWS credentials are deliberately not properties: the SDK's default
 * provider chain reads {@code AWS_ACCESS_KEY_ID}, {@code AWS_SECRET_ACCESS_KEY}
 * and {@code AWS_SESSION_TOKEN}, or an instance role/profile.</p>
 */
@ConfigurationProperties(prefix = "app.otp.sms")
public record OtpSmsProperties(
        boolean enabled,
        String region,
        String senderId,
        String smsType,
        String defaultCountryCode) {

    public OtpSmsProperties {
        region = (region == null || region.isBlank()) ? "us-east-1" : region.trim();
        senderId = senderId == null ? "" : senderId.trim();
        defaultCountryCode = defaultCountryCode == null
                ? "" : defaultCountryCode.replace("+", "").trim();
        smsType = normalizeSmsType(smsType);

        if (!defaultCountryCode.isEmpty() && !defaultCountryCode.matches("[1-9][0-9]{0,2}")) {
            throw new IllegalArgumentException(
                    "app.otp.sms.default-country-code must be 1-3 digits without '+', but was '"
                            + defaultCountryCode + "'");
        }
    }

    private static String normalizeSmsType(String smsType) {
        if (smsType == null || smsType.isBlank()) {
            return "Transactional";
        }
        return switch (smsType.trim().toLowerCase(Locale.ROOT)) {
            case "transactional" -> "Transactional";
            case "promotional" -> "Promotional";
            default -> throw new IllegalArgumentException(
                    "app.otp.sms.sms-type must be 'Transactional' or 'Promotional', but was '"
                            + smsType.trim() + "'");
        };
    }
}
