package com.insurance.insurancemgmt.authentication;

/**
 * Delivers a generated one-time passcode to the user.
 *
 * <p>Kept separate from {@link OtpService} so the code can be logged in local
 * development and sent by email and/or SMS in a configured environment without
 * changing the generation, storage or verification logic.</p>
 */
public interface OtpSender {

    /** Sends {@code code} for the given purpose. Implementations may ignore the mobile number. */
    void send(OtpService.Purpose purpose, String email, String mobileNumber, String code, int expiryMinutes);
}
