package com.insurance.insurancemgmt.authentication;

import com.insurance.insurancemgmt.common.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import software.amazon.awssdk.services.sns.model.PublishRequest;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Sends OTP codes as a text message through Amazon SNS.
 *
 * <p>Only used when {@code app.otp.sms.enabled=true}. The mobile number must
 * resolve to E.164 (for example {@code +919876543210}); numbers without a
 * country code are prefixed with {@code app.otp.sms.default-country-code}
 * when that property is set. The code itself is never logged.</p>
 */
public class SnsOtpSender implements OtpSender {

    private static final Logger log = LoggerFactory.getLogger(SnsOtpSender.class);

    /** E.164: '+' followed by a 1-9 country digit and 7-14 more digits (max 15). */
    private static final Pattern E164 = Pattern.compile("^\\+[1-9][0-9]{7,14}$");

    private static final String SMS_TYPE_ATTRIBUTE = "AWS.SNS.SMS.SMSType";
    private static final String SENDER_ID_ATTRIBUTE = "AWS.SNS.SMS.SenderID";
    private static final String DELIVERY_FAILED_MESSAGE =
            "We could not send the verification text message. Please try again.";

    private final SnsClient snsClient;
    private final OtpSmsProperties properties;

    public SnsOtpSender(SnsClient snsClient, OtpSmsProperties properties) {
        this.snsClient = snsClient;
        this.properties = properties;
    }

    @Override
    public void send(OtpService.Purpose purpose, String email, String mobileNumber,
                     String code, int expiryMinutes) {
        String phoneNumber = toE164(mobileNumber);
        if (phoneNumber == null) {
            // Log only the (masked) number: an unusable recipient is a
            // configuration/input problem, not a transient SNS failure.
            log.warn("OTP SMS not sent purpose={} mobile={} reason=not-e164",
                    purpose, mask(mobileNumber));
            throw new BusinessException(DELIVERY_FAILED_MESSAGE, "OTP_DELIVERY_FAILED", 503);
        }

        try {
            PublishRequest request = PublishRequest.builder()
                    .phoneNumber(phoneNumber)
                    .message("Your verification code is " + code
                            + ". It expires in " + expiryMinutes + " minutes.")
                    .messageAttributes(messageAttributes())
                    .build();

            snsClient.publish(request);
            log.info("OTP SMS sent purpose={} to={}", purpose, mask(phoneNumber));
        } catch (SdkException ex) {
            // Never log the code, even when delivery fails.
            log.error("OTP SMS failed purpose={} to={}", purpose, mask(phoneNumber), ex);
            throw new BusinessException(DELIVERY_FAILED_MESSAGE, "OTP_DELIVERY_FAILED", 503);
        }
    }

    private Map<String, MessageAttributeValue> messageAttributes() {
        Map<String, MessageAttributeValue> attributes = new LinkedHashMap<>();
        attributes.put(SMS_TYPE_ATTRIBUTE, stringAttribute(properties.smsType()));
        if (!properties.senderId().isEmpty()) {
            attributes.put(SENDER_ID_ATTRIBUTE, stringAttribute(properties.senderId()));
        }
        return attributes;
    }

    private static MessageAttributeValue stringAttribute(String value) {
        return MessageAttributeValue.builder().dataType("String").stringValue(value).build();
    }

    /**
     * Converts a stored mobile number to E.164, or returns {@code null} when it
     * cannot be represented safely. Separators (spaces, hyphens, dots,
     * parentheses) are removed, a leading {@code 00} becomes {@code +}, and a
     * local number gets the configured default country code.
     */
    String toE164(String mobileNumber) {
        if (mobileNumber == null) {
            return null;
        }
        String candidate = mobileNumber.replaceAll("[\\s().-]", "");
        if (candidate.startsWith("00")) {
            candidate = "+" + candidate.substring(2);
        }
        if (!candidate.startsWith("+")) {
            String countryCode = properties.defaultCountryCode();
            if (countryCode.isEmpty() || !candidate.matches("[0-9]+")) {
                return null;
            }
            candidate = "+" + countryCode + candidate;
        }
        return E164.matcher(candidate).matches() ? candidate : null;
    }

    static String mask(String mobileNumber) {
        if (mobileNumber == null) {
            return "***";
        }
        String digits = mobileNumber.replaceAll("[^0-9]", "");
        return digits.length() < 4 ? "***" : "***" + digits.substring(digits.length() - 4);
    }
}
