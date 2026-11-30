package com.insurance.insurancemgmt.authentication;

import com.insurance.insurancemgmt.authentication.dto.OtpSentResponse;
import com.insurance.insurancemgmt.common.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Issues and checks one-time passcodes for email + mobile verification.
 *
 * Codes are kept in memory (lost on restart) and "delivered" by logging them,
 * since no email/SMS gateway is wired up yet.
 */
@Service
public class OtpService {

    private static final Logger log = LoggerFactory.getLogger(OtpService.class);

    static final int OTP_EXPIRY_MINUTES = 10;
    static final int RESEND_COOLDOWN_SECONDS = 30;
    static final int MAX_ATTEMPTS = 5;

    /** What a code was issued for, so a sign-up code can't verify an existing account and vice versa. */
    public enum Purpose { REGISTRATION, ACCOUNT_VERIFICATION }

    private record OtpEntry(String code, LocalDateTime issuedAt, LocalDateTime expiry, int attempts) {}

    private final ConcurrentHashMap<String, OtpEntry> otpStore = new ConcurrentHashMap<>();
    private final OtpGenerator generator;

    public OtpService(OtpGenerator generator) {
        this.generator = generator;
    }

    public OtpSentResponse generateAndSend(Purpose purpose, String email, String mobileNumber) {
        String key = key(purpose, email);
        LocalDateTime now = LocalDateTime.now();

        OtpEntry existing = otpStore.get(key);
        if (existing != null
                && Duration.between(existing.issuedAt(), now).getSeconds() < RESEND_COOLDOWN_SECONDS) {
            throw new BusinessException(
                    "Please wait " + RESEND_COOLDOWN_SECONDS + " seconds before requesting a new OTP",
                    "OTP_RATE_LIMIT", 429);
        }

        String otp = generator.generate();
        otpStore.put(key, new OtpEntry(otp, now, now.plusMinutes(OTP_EXPIRY_MINUTES), 0));

        // Simulated delivery: replace with a real email/SMS gateway.
        log.info("=== OTP ({}) === email={} mobile={} code={} expires={}",
                purpose, email, mobileNumber, otp, now.plusMinutes(OTP_EXPIRY_MINUTES));

        return new OtpSentResponse(email, mobileNumber,
                "OTP sent to email and mobile number. Valid for " + OTP_EXPIRY_MINUTES + " minutes.",
                OTP_EXPIRY_MINUTES);
    }

    /** Consumes the code on success; throws a 400 BusinessException otherwise. */
    public void verify(Purpose purpose, String email, String otpCode) {
        String key = key(purpose, email);
        OtpEntry entry = otpStore.get(key);
        if (entry == null) {
            throw new BusinessException("No OTP was requested, or it has expired. Please request a new one.",
                    "OTP_NOT_FOUND", 400);
        }
        if (LocalDateTime.now().isAfter(entry.expiry())) {
            otpStore.remove(key);
            throw new BusinessException("OTP has expired. Please request a new one.", "OTP_EXPIRED", 400);
        }
        if (!entry.code().equals(otpCode)) {
            int attempts = entry.attempts() + 1;
            if (attempts >= MAX_ATTEMPTS) {
                otpStore.remove(key);
                throw new BusinessException("Too many incorrect attempts. Please request a new OTP.",
                        "OTP_ATTEMPTS_EXCEEDED", 400);
            }
            otpStore.put(key, new OtpEntry(entry.code(), entry.issuedAt(), entry.expiry(), attempts));
            throw new BusinessException("Invalid OTP code", "INVALID_OTP", 400);
        }
        otpStore.remove(key);
    }

    public void discard(Purpose purpose, String email) {
        otpStore.remove(key(purpose, email));
    }

    private static String key(Purpose purpose, String email) {
        return purpose + ":" + email.toLowerCase();
    }
}
