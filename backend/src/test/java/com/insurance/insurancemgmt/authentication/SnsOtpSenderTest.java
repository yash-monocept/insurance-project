package com.insurance.insurancemgmt.authentication;

import com.insurance.insurancemgmt.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import software.amazon.awssdk.services.sns.model.PublishResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SnsOtpSenderTest {

    private final SnsClient snsClient = mock(SnsClient.class);

    private SnsOtpSender sender(String senderId, String smsType, String defaultCountryCode) {
        return new SnsOtpSender(snsClient,
                new OtpSmsProperties(true, "us-east-1", senderId, smsType, defaultCountryCode));
    }

    @Test
    void publishesTheCodeToAnE164Number() {
        when(snsClient.publish(any(PublishRequest.class)))
                .thenReturn(PublishResponse.builder().messageId("message-1").build());

        sender("", "Transactional", "")
                .send(OtpService.Purpose.REGISTRATION, "alice@example.com",
                        "+1 (555) 000-1234", "123456", 10);

        ArgumentCaptor<PublishRequest> captor = ArgumentCaptor.forClass(PublishRequest.class);
        verify(snsClient).publish(captor.capture());

        PublishRequest request = captor.getValue();
        assertThat(request.phoneNumber()).isEqualTo("+15550001234");
        assertThat(request.message()).contains("123456").contains("10 minutes");
        assertThat(request.messageAttributes().get("AWS.SNS.SMS.SMSType").stringValue())
                .isEqualTo("Transactional");
        assertThat(request.messageAttributes()).doesNotContainKey("AWS.SNS.SMS.SenderID");
    }

    @Test
    void prefixesALocalNumberWithTheConfiguredCountryCode() {
        when(snsClient.publish(any(PublishRequest.class)))
                .thenReturn(PublishResponse.builder().build());

        sender("", "Transactional", "91")
                .send(OtpService.Purpose.REGISTRATION, "alice@example.com",
                        "98765 43210", "123456", 10);

        ArgumentCaptor<PublishRequest> captor = ArgumentCaptor.forClass(PublishRequest.class);
        verify(snsClient).publish(captor.capture());
        assertThat(captor.getValue().phoneNumber()).isEqualTo("+919876543210");
    }

    @Test
    void forwardsTheSenderIdAndSmsType() {
        when(snsClient.publish(any(PublishRequest.class)))
                .thenReturn(PublishResponse.builder().build());

        sender("INSURE", "promotional", "91")
                .send(OtpService.Purpose.ACCOUNT_VERIFICATION, "alice@example.com",
                        "+919876543210", "123456", 10);

        ArgumentCaptor<PublishRequest> captor = ArgumentCaptor.forClass(PublishRequest.class);
        verify(snsClient).publish(captor.capture());
        assertThat(captor.getValue().messageAttributes().get("AWS.SNS.SMS.SMSType").stringValue())
                .isEqualTo("Promotional");
        assertThat(captor.getValue().messageAttributes().get("AWS.SNS.SMS.SenderID").stringValue())
                .isEqualTo("INSURE");
    }

    @Test
    void rejectsANumberThatCannotBeConvertedToE164WithoutCallingAws() {
        BusinessException failure = catchThrowableOfType(
                () -> sender("", "Transactional", "").send(OtpService.Purpose.REGISTRATION,
                        "alice@example.com", "9876543210", "123456", 10),
                BusinessException.class);

        assertThat(failure.getErrorCode()).isEqualTo("OTP_DELIVERY_FAILED");
        assertThat(failure.getStatusCode()).isEqualTo(503);
        verify(snsClient, never()).publish(any(PublishRequest.class));
    }

    @Test
    void mapsSnsFailuresToAServiceUnavailableError() {
        when(snsClient.publish(any(PublishRequest.class)))
                .thenThrow(SdkClientException.create("credentials not found"));

        BusinessException failure = catchThrowableOfType(
                () -> sender("", "Transactional", "91").send(OtpService.Purpose.REGISTRATION,
                        "alice@example.com", "9876543210", "123456", 10),
                BusinessException.class);

        assertThat(failure.getErrorCode()).isEqualTo("OTP_DELIVERY_FAILED");
        assertThat(failure.getStatusCode()).isEqualTo(503);
    }
}
