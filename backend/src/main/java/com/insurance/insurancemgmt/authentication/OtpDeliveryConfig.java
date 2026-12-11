package com.insurance.insurancemgmt.authentication;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sns.SnsClient;

import java.util.ArrayList;
import java.util.List;

/**
 * Chooses how OTP codes are delivered.
 *
 * <p>Both remote channels are opt-in and independent. With both disabled (the
 * default) the code is logged, so local development and tests need no SMTP
 * account and make no AWS calls. Email goes through Spring Boot's
 * auto-configured {@link JavaMailSender} (AWS SES by default); SMS goes through
 * Amazon SNS. When both are enabled the same code is sent on both channels and
 * delivery succeeds if at least one of them works.</p>
 */
@Configuration
@EnableConfigurationProperties({OtpEmailProperties.class, OtpSmsProperties.class})
public class OtpDeliveryConfig {

    @Bean
    @ConditionalOnProperty(name = "app.otp.sms.enabled", havingValue = "true")
    SnsClient snsClient(OtpSmsProperties properties) {
        return SnsClient.builder()
                .region(Region.of(properties.region()))
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
    }

    @Bean
    OtpSender otpSender(ObjectProvider<JavaMailSender> mailSender,
                        ObjectProvider<SnsClient> snsClient,
                        OtpEmailProperties emailProperties,
                        OtpSmsProperties smsProperties) {
        List<OtpSender> senders = new ArrayList<>(2);

        if (emailProperties.enabled()) {
            senders.add(new SmtpOtpSender(mailSender.getObject(), emailProperties.from()));
        }
        if (smsProperties.enabled()) {
            senders.add(new SnsOtpSender(snsClient.getObject(), smsProperties));
        }

        if (senders.isEmpty()) {
            return new LoggingOtpSender();
        }
        return senders.size() == 1 ? senders.get(0) : new CompositeOtpSender(senders);
    }
}
