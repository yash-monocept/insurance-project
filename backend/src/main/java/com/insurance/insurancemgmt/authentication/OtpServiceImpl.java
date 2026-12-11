package com.insurance.insurancemgmt.authentication;

import com.insurance.insurancemgmt.authentication.dto.OtpSentResponse;
import com.insurance.insurancemgmt.common.exception.BusinessException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory implementation of {@link OtpService}.
 *
 * <p>Codes are kept in memory (lost on restart). Delivery is delegated to an
 * {@link OtpSender}: the default logs the code for local development, while a
 * configured environment sends it by email and/or SMS.</p>
 */
@Service
public class OtpServiceImpl implements OtpService {

    static final int OTP_EXPIRY_MINUTES = 10;
    static final int RESEND_COOLDOWN_SECONDS = 30;
    static final int MAX_ATTEMPTS = 5;

    private record OtpEntry(String code, LocalDateTime issuedAt, LocalDateTime expiry, int attempts) {}

    private final ConcurrentHashMap<String, OtpEntry> otpStore = new ConcurrentHashMap<>();
    private final OtpGenerator generator;
    private final OtpSender sender;

    public OtpServiceImpl(OtpGenerator generator, OtpSender sender) {
        this.generator = generator;
        this.sender = sender;
    }

    @Override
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

        // Send first, then store. A failed delivery must not leave a code the
        // user never received, and removing the old entry means only the code
        // that was actually delivered can be used.
        otpStore.remove(key);
        sender.send(purpose, email, mobileNumber, otp, OTP_EXPIRY_MINUTES);
        otpStore.put(key, new OtpEntry(otp, now, now.plusMinutes(OTP_EXPIRY_MINUTES), 0));

        return new OtpSentResponse(email, mobileNumber,
                "A 6-digit code was sent. It is valid for " + OTP_EXPIRY_MINUTES + " minutes.",
                OTP_EXPIRY_MINUTES);
    }

    @Override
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

    @Override
    public void discard(Purpose purpose, String email) {
        otpStore.remove(key(purpose, email));
    }

    private static String key(Purpose purpose, String email) {
        return purpose + ":" + email.toLowerCase();
    }
}
