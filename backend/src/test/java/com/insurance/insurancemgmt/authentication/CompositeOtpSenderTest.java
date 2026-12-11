package com.insurance.insurancemgmt.authentication;

import com.insurance.insurancemgmt.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class CompositeOtpSenderTest {

    private final OtpSender emailSender = mock(OtpSender.class);
    private final OtpSender smsSender = mock(OtpSender.class);
    private final CompositeOtpSender sender = new CompositeOtpSender(List.of(emailSender, smsSender));

    @Test
    void triesEveryChannelEvenWhenOneFails() {
        doThrow(new BusinessException("email is down", "OTP_DELIVERY_FAILED", 503))
                .when(emailSender).send(any(), anyString(), anyString(), anyString(), anyInt());

        sender.send(OtpService.Purpose.REGISTRATION, "alice@example.com", "+919876543210", "123456", 10);

        verify(emailSender).send(any(), anyString(), anyString(), anyString(), anyInt());
        verify(smsSender).send(any(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void failsWith503OnlyWhenEveryChannelFails() {
        doThrow(new BusinessException("email is down", "OTP_DELIVERY_FAILED", 503))
                .when(emailSender).send(any(), anyString(), anyString(), anyString(), anyInt());
        doThrow(new BusinessException("sms is down", "OTP_DELIVERY_FAILED", 503))
                .when(smsSender).send(any(), anyString(), anyString(), anyString(), anyInt());

        BusinessException failure = catchThrowableOfType(
                () -> sender.send(OtpService.Purpose.REGISTRATION,
                        "alice@example.com", "+919876543210", "123456", 10),
                BusinessException.class);

        assertThat(failure.getErrorCode()).isEqualTo("OTP_DELIVERY_FAILED");
        assertThat(failure.getStatusCode()).isEqualTo(503);
        assertThat(failure.getSuppressed()).hasSize(2);
    }
}
