package com.insurance.insurancemgmt.authentication;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mail.javamail.JavaMailSender;
import software.amazon.awssdk.services.sns.SnsClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class OtpDeliveryConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(OtpDeliveryConfig.class)
            .withBean(JavaMailSender.class, () -> mock(JavaMailSender.class));

    @Test
    void logsTheCodeWhenNoRemoteChannelIsEnabled() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(OtpSender.class)).isInstanceOf(LoggingOtpSender.class);
        });
    }

    @Test
    void usesEmailWhenOnlyEmailIsEnabled() {
        runner.withPropertyValues(
                        "app.otp.email.enabled=true",
                        "app.otp.email.from=no-reply@example.com")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(OtpSender.class)).isInstanceOf(SmtpOtpSender.class);
                });
    }

    @Test
    void usesSmsWhenOnlySmsIsEnabled() {
        runner.withPropertyValues("app.otp.sms.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(SnsClient.class);
                    assertThat(context.getBean(OtpSender.class)).isInstanceOf(SnsOtpSender.class);
                });
    }

    @Test
    void combinesBothChannelsWhenBothAreEnabled() {
        runner.withPropertyValues(
                        "app.otp.email.enabled=true",
                        "app.otp.email.from=no-reply@example.com",
                        "app.otp.sms.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(SnsClient.class);
                    assertThat(context.getBean(OtpSender.class)).isInstanceOf(CompositeOtpSender.class);
                });
    }
}
