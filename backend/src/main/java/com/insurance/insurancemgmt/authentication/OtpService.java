package com.insurance.insurancemgmt.authentication;

import com.insurance.insurancemgmt.authentication.dto.OtpSentResponse;

/**
 * Contract for issuing and checking one-time passcodes.
 *
 * <p>Keeping this as an interface lets the rest of the application depend on
 * the behaviour (send a code, verify a code) instead of the in-memory
 * implementation. A future SMS/email gateway implementation can replace
 * {@link OtpServiceImpl} without touching {@link AuthServiceImpl}.</p>
 */
public interface OtpService {

    /** What a code was issued for, so a sign-up code cannot verify an existing account and vice versa. */
    enum Purpose { REGISTRATION, ACCOUNT_VERIFICATION }

    /** Issues a new code and delivers it to the given email address (and, if the channel supports it, mobile number). */
    OtpSentResponse generateAndSend(Purpose purpose, String email, String mobileNumber);

    /** Consumes the code on success; throws a 400 BusinessException otherwise. */
    void verify(Purpose purpose, String email, String otpCode);

    /** Forgets any outstanding code for this purpose and email. */
    void discard(Purpose purpose, String email);
}
