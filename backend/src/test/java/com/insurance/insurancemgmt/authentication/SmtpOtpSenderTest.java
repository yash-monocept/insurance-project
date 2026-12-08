package com.insurance.insurancemgmt.authentication;

import com.insurance.insurancemgmt.common.exception.BusinessException;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SmtpOtpSenderTest {

    private final JavaMailSender mailSender = mock(JavaMailSender.class);
    private final SmtpOtpSender sender = new SmtpOtpSender(mailSender, "no-reply@example.com");

    @Test
    void buildsAnEmailWithTheCodeAndSendsIt() throws Exception {
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        when(mailSender.createMimeMessage()).thenReturn(message);

        sender.send(OtpService.Purpose.REGISTRATION, "alice@example.com", "9876543210", "123456", 10);

        verify(mailSender).send(message);
        assertThat(message.getSubject()).isEqualTo("Your verification code");
        assertThat(message.getRecipients(Message.RecipientType.TO)[0].toString())
                .isEqualTo("alice@example.com");
        assertThat(message.getFrom()[0].toString()).isEqualTo("no-reply@example.com");
    }

    @Test
    void mapsSmtpFailuresToAServiceUnavailableError() {
        when(mailSender.createMimeMessage())
                .thenThrow(new MailPreparationException("SMTP is down"));

        BusinessException failure = catchThrowableOfType(
                () -> sender.send(OtpService.Purpose.REGISTRATION,
                        "alice@example.com", "9876543210", "123456", 10),
                BusinessException.class);

        assertThat(failure.getErrorCode()).isEqualTo("OTP_DELIVERY_FAILED");
        assertThat(failure.getStatusCode()).isEqualTo(503);
    }
}
