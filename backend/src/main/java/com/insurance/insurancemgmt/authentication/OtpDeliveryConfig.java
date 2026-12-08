package com.insurance.insurancemgmt.authentication;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;

/**
 * Chooses how OTP codes are delivered.
 *
 * <p>Email is opt-in: with {@code app.otp.email.enabled=false} (the default)
 * the code is logged, so local development and tests need no SMTP account.
 * With it set to {@code true}, Spring Boot's auto-configured
 * {@link JavaMailSender} sends through the configured relay (AWS SES by
 * default).</p>
 */
@Configuration
@EnableConfigurationProperties(OtpEmailProperties.class)
public class OtpDeliveryConfig {

    @Bean
    @ConditionalOnProperty(name = "app.otp.email.enabled", havingValue = "true")
    OtpSender smtpOtpSender(JavaMailSender mailSender, OtpEmailProperties properties) {
        return new SmtpOtpSender(mailSender, properties.from());
    }

    @Bean
    @ConditionalOnProperty(name = "app.otp.email.enabled", havingValue = "false", matchIfMissing = true)
    OtpSender loggingOtpSender() {
        return new LoggingOtpSender();
    }
}
