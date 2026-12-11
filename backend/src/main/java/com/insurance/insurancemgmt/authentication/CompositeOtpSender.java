package com.insurance.insurancemgmt.authentication;

import com.insurance.insurancemgmt.common.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Delivers the same OTP through every enabled channel (for example email and
 * SMS at once).
 *
 * <p>Delivery succeeds when at least one channel accepts the code, so a broken
 * SMS setup does not block a working inbox. If every channel fails, the call
 * fails with the same {@code 503 OTP_DELIVERY_FAILED} a single channel would
 * return, so {@link OtpServiceImpl} still never stores a code the user did not
 * receive.</p>
 */
public class CompositeOtpSender implements OtpSender {

    private static final Logger log = LoggerFactory.getLogger(CompositeOtpSender.class);

    private final List<OtpSender> delegates;

    public CompositeOtpSender(List<OtpSender> delegates) {
        if (delegates == null || delegates.isEmpty()) {
            throw new IllegalArgumentException("At least one OTP sender is required");
        }
        this.delegates = List.copyOf(delegates);
    }

    @Override
    public void send(OtpService.Purpose purpose, String email, String mobileNumber,
                     String code, int expiryMinutes) {
        List<RuntimeException> failures = new ArrayList<>(delegates.size());

        for (OtpSender delegate : delegates) {
            try {
                delegate.send(purpose, email, mobileNumber, code, expiryMinutes);
            } catch (RuntimeException ex) {
                failures.add(ex);
            }
        }

        if (failures.size() == delegates.size()) {
            BusinessException failure = new BusinessException(
                    "We could not send the verification code. Please try again.",
                    "OTP_DELIVERY_FAILED", 503);
            failures.forEach(failure::addSuppressed);
            throw failure;
        }

        if (!failures.isEmpty()) {
            log.warn("OTP delivered on {} of {} channel(s); {} failed",
                    delegates.size() - failures.size(), delegates.size(), failures.size());
        }
    }
}
