package com.insurance.insurancemgmt.integration.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorDetail;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Idempotency decisions for partner messages (ADR-0006).
 *
 * <p>{@link #evaluate} decides whether a delivery is new, a replay of the
 * same payload (return the stored snapshot), or a conflicting reuse of the
 * key with a different payload ({@code 409 DUPLICATE_REQUEST}).
 * {@link #remember} stores the first delivery's key, payload hash and response
 * snapshot.</p>
 */
public class IdempotencyService {

    private final IdempotencyKeyRepository repository;
    private final Clock clock;

    public IdempotencyService(IdempotencyKeyRepository repository, Clock clock) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Transactional(readOnly = true)
    public IdempotencyOutcome evaluate(String partnerCode, String idempotencyKey,
                                       String requestHash) {
        String partner = normalizePartner(partnerCode);
        String key = requireText(idempotencyKey, "idempotencyKey");
        String hash = requireText(requestHash, "requestHash");
        Optional<IdempotencyKey> existing = repository
                .findByPartnerCodeAndIdempotencyKey(partner, key);
        if (existing.isEmpty()) {
            return new IdempotencyOutcome(false, null);
        }
        IdempotencyKey record = existing.get();
        if (record.getRequestHash().equals(hash)) {
            return new IdempotencyOutcome(true, record);
        }
        throw duplicateRequest();
    }

    /**
     * Records the first delivery. If the key already exists with the same
     * payload hash the existing row is returned; a different hash is
     * {@code DUPLICATE_REQUEST}.
     */
    @Transactional
    public IdempotencyKey remember(String partnerCode, String idempotencyKey, String requestHash,
                                   Long requestId, JsonNode responseSnapshot,
                                   Integer responseStatus, Instant expiresAt) {
        return remember(partnerCode, idempotencyKey, requestHash, requestId,
                responseSnapshot, responseStatus, expiresAt, clock.instant());
    }

    /**
     * Records the first delivery with an explicit creation timestamp, so the
     * expiry is always exactly {@code createdAt + idempotencyExpirationDays}
     * regardless of clock drift between callers.
     */
    @Transactional
    public IdempotencyKey remember(String partnerCode, String idempotencyKey, String requestHash,
                                   Long requestId, JsonNode responseSnapshot,
                                   Integer responseStatus, Instant expiresAt, Instant createdAt) {
        String partner = normalizePartner(partnerCode);
        String key = requireText(idempotencyKey, "idempotencyKey");
        String hash = requireText(requestHash, "requestHash");
        Optional<IdempotencyKey> existing = repository
                .findByPartnerCodeAndIdempotencyKey(partner, key);
        if (existing.isPresent()) {
            IdempotencyKey record = existing.get();
            if (record.getRequestHash().equals(hash)) {
                return record;
            }
            throw duplicateRequest();
        }
        IdempotencyKey record = new IdempotencyKey(
                partner, key, hash, requestId, responseSnapshot, responseStatus,
                createdAt, expiresAt);
        return repository.saveAndFlush(record);
    }

    @Transactional(readOnly = true)
    public Optional<IdempotencyKey> find(String partnerCode, String idempotencyKey) {
        if (partnerCode == null || idempotencyKey == null) {
            return Optional.empty();
        }
        return repository.findByPartnerCodeAndIdempotencyKey(
                normalizePartner(partnerCode), idempotencyKey);
    }

    private IntegrationException duplicateRequest() {
        return new IntegrationException(
                IntegrationErrorCode.DUPLICATE_REQUEST,
                "Idempotency key was already used with a different payload",
                null,
                List.of(new IntegrationErrorDetail("header.idempotencyKey",
                        "same idempotency key with a different request hash")));
    }

    private String normalizePartner(String partnerCode) {
        return requireText(partnerCode, "partnerCode").trim().toUpperCase(Locale.ROOT);
    }

    private String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    /**
     * Result of an idempotency lookup. {@code replay=false} with a null
     * record means the delivery is new; {@code replay=true} carries the stored
     * record whose response snapshot must be returned.
     */
    public record IdempotencyOutcome(boolean replay, IdempotencyKey record) {
    }
}
