package com.insurance.insurancemgmt.authentication;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings for email delivery of OTP codes.
 *
 * <p>SMTP connection details come from Spring Boot's standard
 * {@code spring.mail.*} properties; this record only controls whether email is
 * used and which verified sender address is put on the message.</p>
 */
@ConfigurationProperties(prefix = "app.otp.email")
public record OtpEmailProperties(boolean enabled, String from) {
}
