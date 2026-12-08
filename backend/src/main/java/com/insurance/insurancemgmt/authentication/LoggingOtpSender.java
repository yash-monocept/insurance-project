package com.insurance.insurancemgmt.authentication;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Development/test delivery: prints the code to the backend log, exactly like
 * the original simulated delivery.
 */
public class LoggingOtpSender implements OtpSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingOtpSender.class);

    @Override
    public void send(OtpService.Purpose purpose, String email, String mobileNumber,
                     String code, int expiryMinutes) {
        log.info("=== OTP ({}) === email={} mobile={} code={} expiresIn={} minutes",
                purpose, email, mobileNumber, code, expiryMinutes);
    }
}
