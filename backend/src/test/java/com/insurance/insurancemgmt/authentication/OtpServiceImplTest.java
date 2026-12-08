package com.insurance.insurancemgmt.authentication;

import com.insurance.insurancemgmt.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OtpServiceImplTest {

    private static final String EMAIL = "alice@example.com";

    private final List<String> sent = new ArrayList<>();
    private final OtpServiceImpl service = new OtpServiceImpl(
            () -> "123456",
            (purpose, email, mobileNumber, code, expiryMinutes) -> sent.add(code));

    @Test
    void sendsTheGeneratedCodeAndAcceptsItOnlyOnce() {
        service.generateAndSend(OtpService.Purpose.REGISTRATION, EMAIL, "9876543210");

        assertThat(sent).containsExactly("123456");

        service.verify(OtpService.Purpose.REGISTRATION, EMAIL, "123456");

        BusinessException secondUse = catchThrowableOfType(
                () -> service.verify(OtpService.Purpose.REGISTRATION, EMAIL, "123456"),
                BusinessException.class);
        assertThat(secondUse.getErrorCode()).isEqualTo("OTP_NOT_FOUND");
    }

    @Test
    void matchesTheEmailCaseInsensitively() {
        service.generateAndSend(OtpService.Purpose.REGISTRATION, "Alice@Example.com", "9876543210");

        service.verify(OtpService.Purpose.REGISTRATION, "alice@example.com", "123456");
    }

    @Test
    void keepsSignUpAndAccountVerificationCodesSeparate() {
        service.generateAndSend(OtpService.Purpose.REGISTRATION, EMAIL, "9876543210");

        BusinessException wrongPurpose = catchThrowableOfType(
                () -> service.verify(OtpService.Purpose.ACCOUNT_VERIFICATION, EMAIL, "123456"),
                BusinessException.class);
        assertThat(wrongPurpose.getErrorCode()).isEqualTo("OTP_NOT_FOUND");
    }

    @Test
    void rejectsTheCodeAfterFiveWrongAttempts() {
        service.generateAndSend(OtpService.Purpose.REGISTRATION, EMAIL, "9876543210");

        for (int attempt = 1; attempt <= 4; attempt++) {
            BusinessException invalid = catchThrowableOfType(
                    () -> service.verify(OtpService.Purpose.REGISTRATION, EMAIL, "000000"),
                    BusinessException.class);
            assertThat(invalid.getErrorCode()).isEqualTo("INVALID_OTP");
        }

        BusinessException exceeded = catchThrowableOfType(
                () -> service.verify(OtpService.Purpose.REGISTRATION, EMAIL, "000000"),
                BusinessException.class);
        assertThat(exceeded.getErrorCode()).isEqualTo("OTP_ATTEMPTS_EXCEEDED");

        // The code is gone, so even the correct value no longer works.
        BusinessException afterLockout = catchThrowableOfType(
                () -> service.verify(OtpService.Purpose.REGISTRATION, EMAIL, "123456"),
                BusinessException.class);
        assertThat(afterLockout.getErrorCode()).isEqualTo("OTP_NOT_FOUND");
    }

    @Test
    void enforcesTheResendCooldown() {
        service.generateAndSend(OtpService.Purpose.REGISTRATION, EMAIL, "9876543210");

        BusinessException cooldown = catchThrowableOfType(
                () -> service.generateAndSend(OtpService.Purpose.REGISTRATION, EMAIL, "9876543210"),
                BusinessException.class);
        assertThat(cooldown.getErrorCode()).isEqualTo("OTP_RATE_LIMIT");
    }

    @Test
    void doesNotStoreACodeWhenDeliveryFails() {
        OtpServiceImpl broken = new OtpServiceImpl(
                () -> "123456",
                (purpose, email, mobileNumber, code, expiryMinutes) -> {
                    throw new IllegalStateException("SMTP is down");
                });

        assertThatThrownBy(() -> broken.generateAndSend(
                OtpService.Purpose.REGISTRATION, EMAIL, "9876543210"))
                .isInstanceOf(IllegalStateException.class);

        BusinessException notStored = catchThrowableOfType(
                () -> broken.verify(OtpService.Purpose.REGISTRATION, EMAIL, "123456"),
                BusinessException.class);
        assertThat(notStored.getErrorCode()).isEqualTo("OTP_NOT_FOUND");
    }

    @Test
    void discardForgetsAnOutstandingCode() {
        service.generateAndSend(OtpService.Purpose.REGISTRATION, EMAIL, "9876543210");
        service.discard(OtpService.Purpose.REGISTRATION, EMAIL);

        BusinessException discarded = catchThrowableOfType(
                () -> service.verify(OtpService.Purpose.REGISTRATION, EMAIL, "123456"),
                BusinessException.class);
        assertThat(discarded.getErrorCode()).isEqualTo("OTP_NOT_FOUND");
    }
}
