package com.insurance.insurancemgmt.authentication;

import com.insurance.insurancemgmt.authentication.dto.LoginRequest;
import com.insurance.insurancemgmt.authentication.dto.OtpSentResponse;
import com.insurance.insurancemgmt.authentication.dto.OtpVerifyRequest;
import com.insurance.insurancemgmt.authentication.dto.RegisterRequest;
import com.insurance.insurancemgmt.common.dto.AuthResponse;

/**
 * Contract for sign-up, sign-in and account verification.
 *
 * <p>Sign-in accepts either the registered email address or the registered
 * mobile number. An account that has not verified both contacts is never given
 * a usable session: login reports {@code ACCOUNT_NOT_VERIFIED} and an OTP is
 * sent, then verification returns the session.</p>
 */
public interface AuthService {

    /** Step 1 of sign-up: validate, remember the details, and send an OTP. */
    OtpSentResponse register(RegisterRequest request);

    /** Step 2 of sign-up: check the OTP, then create the (already verified) account. */
    AuthResponse verifyRegistration(OtpVerifyRequest request);

    OtpSentResponse resendRegistrationOtp(String email);

    /** Signs in with an email address or mobile number. */
    AuthResponse login(LoginRequest request);

    /** Sends an OTP to an existing, not-yet-verified account after re-checking the password. */
    OtpSentResponse sendAccountVerificationOtp(String identifier, String password);

    /** Verifies an existing account with an OTP and returns a usable session. */
    AuthResponse verifyAccount(String identifier, String password, String otpCode);
}
