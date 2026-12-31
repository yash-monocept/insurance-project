package com.insurance.insurancemgmt.integration.security;

import java.time.Instant;

/**
 * Tracks accepted request signatures for the lifetime of the timestamp
 * window so an identical signed request cannot be accepted twice
 * (ADR-0003, {@code REPLAY_DETECTED}).
 */
public interface ReplayGuard {

    /**
     * Atomically records a signature if it has not been seen within its
     * validity window.
     *
     * @param keyId     partner key identifier
     * @param timestamp signing timestamp (used to expire the entry)
     * @param signature canonical {@code v1=...} signature header
     * @return {@code true} if this is the first time the signature is seen,
     *         {@code false} if it was already accepted
     */
    boolean registerIfFresh(String keyId, Instant timestamp, String signature);
}
