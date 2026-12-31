package com.insurance.insurancemgmt.integration.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Persists integration requests, enforces the ADR-0006 state machine with
 * compare-and-set updates, and appends every transition to the status
 * history in the same transaction.
 */
public class IntegrationRequestService {

    private final IntegrationRequestRepository requestRepository;
    private final IntegrationStatusHistoryRepository historyRepository;
    private final Clock clock;

    public IntegrationRequestService(IntegrationRequestRepository requestRepository,
                                     IntegrationStatusHistoryRepository historyRepository,
                                     Clock clock) {
        this.requestRepository = Objects.requireNonNull(requestRepository, "requestRepository");
        this.historyRepository = Objects.requireNonNull(historyRepository, "historyRepository");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Transactional
    public IntegrationRequest createRequest(UUID correlationId, UUID requestMessageId,
                                            String partnerCode, String messageType,
                                            String schemaVersion, String idempotencyKey,
                                            JsonNode requestPayload) {
        return createRequest(correlationId, requestMessageId, partnerCode, messageType,
                schemaVersion, idempotencyKey, requestPayload, null);
    }

    /**
     * Creates the request row in {@code RECEIVED} and appends the initial
     * history entry. Duplicate correlation ids surface as the database unique
     * constraint failure ({@code DataIntegrityViolationException}).
     */
    @Transactional
    public IntegrationRequest createRequest(UUID correlationId, UUID requestMessageId,
                                            String partnerCode, String messageType,
                                            String schemaVersion, String idempotencyKey,
                                            JsonNode requestPayload, String reason) {
        return createRequest(correlationId, requestMessageId, partnerCode, messageType,
                schemaVersion, idempotencyKey, requestPayload, reason, null, null, null);
    }

    /**
     * Creates the request row in {@code RECEIVED} together with the envelope
     * actor metadata needed for ownership checks (M10) and for rebuilding the
     * envelope on admin retry/replay (M9).
     */
    @Transactional
    public IntegrationRequest createRequest(UUID correlationId, UUID requestMessageId,
                                            String partnerCode, String messageType,
                                            String schemaVersion, String idempotencyKey,
                                            JsonNode requestPayload, String reason,
                                            Long actorId, String actorRole,
                                            String metadataSource) {
        Instant now = clock.instant();
        IntegrationRequest request = new IntegrationRequest(
                Objects.requireNonNull(correlationId, "correlationId"),
                Objects.requireNonNull(requestMessageId, "requestMessageId"),
                normalizePartnerCode(partnerCode),
                requireText(messageType, "messageType"),
                requireText(schemaVersion, "schemaVersion"),
                requireText(idempotencyKey, "idempotencyKey"),
                Objects.requireNonNull(requestPayload, "requestPayload"),
                now,
                actorId,
                truncateToNull(actorRole, 20),
                truncateToNull(metadataSource, 60));
        IntegrationRequest saved = requestRepository.saveAndFlush(request);
        historyRepository.save(new IntegrationStatusHistory(
                saved, null, IntegrationStatus.RECEIVED, reason, now));
        return saved;
    }

    private String truncateToNull(String value, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }

    /**
     * Applies one state-machine transition using {@code UPDATE ... WHERE
     * correlation_id = ? AND status = ?}. Illegal transitions are rejected
     * before touching the database; a CAS miss returns
     * {@code applied=false} with the freshly read current row.
     */
    @Transactional
    public IntegrationTransitionResult transition(UUID correlationId,
                                                  IntegrationStatus expected,
                                                  IntegrationStatus target,
                                                  String reason) {
        Objects.requireNonNull(correlationId, "correlationId");
        IntegrationStatus.requireTransition(expected, target);
        Instant now = clock.instant();
        Instant completedAt = target.isTerminal() ? now : null;
        int updated = requestRepository.compareAndSetStatus(
                correlationId, expected, target, now, completedAt);
        if (updated == 1) {
            IntegrationRequest current = requestRepository.findByCorrelationId(correlationId)
                    .orElseThrow(() -> new IllegalStateException(
                            "Updated integration request disappeared for " + correlationId));
            historyRepository.save(new IntegrationStatusHistory(
                    current, expected, target, reason, now));
            return new IntegrationTransitionResult(true, current);
        }
        IntegrationRequest current = requestRepository.findByCorrelationId(correlationId)
                .orElseThrow(() -> new IntegrationRequestNotFoundException(correlationId));
        return new IntegrationTransitionResult(false, current);
    }

    /**
     * Compare-and-set transition that atomically stores the partner reference
     * (for example {@code SUBMITTED -> AWAITING_CALLBACK} in M5). History is
     * appended only when the CAS update succeeds.
     */
    @Transactional
    public IntegrationTransitionResult transitionWithPartnerReference(
            UUID correlationId, IntegrationStatus expected, IntegrationStatus target,
            String partnerReference, String reason) {
        Objects.requireNonNull(correlationId, "correlationId");
        IntegrationStatus.requireTransition(expected, target);
        String reference = requireText(partnerReference, "partnerReference");
        if (reference.length() > 100) {
            reference = reference.substring(0, 100);
        }
        Instant now = clock.instant();
        Instant completedAt = target.isTerminal() ? now : null;
        int updated = requestRepository.compareAndSetStatusWithPartnerReference(
                correlationId, expected, target, reference, now, completedAt);
        if (updated == 1) {
            IntegrationRequest current = requestRepository.findByCorrelationId(correlationId)
                    .orElseThrow(() -> new IllegalStateException(
                            "Updated integration request disappeared for " + correlationId));
            historyRepository.save(new IntegrationStatusHistory(
                    current, expected, target, reason, now));
            return new IntegrationTransitionResult(true, current);
        }
        IntegrationRequest current = requestRepository.findByCorrelationId(correlationId)
                .orElseThrow(() -> new IntegrationRequestNotFoundException(correlationId));
        return new IntegrationTransitionResult(false, current);
    }

    /**
     * Compare-and-set transition that atomically stores the failure code and
     * message. Long messages are truncated to the column limit.
     */
    @Transactional
    public IntegrationTransitionResult transitionWithFailure(
            UUID correlationId, IntegrationStatus expected, IntegrationStatus target,
            String failureCode, String failureMessage, String reason) {
        Objects.requireNonNull(correlationId, "correlationId");
        IntegrationStatus.requireTransition(expected, target);
        String code = truncate(requireText(failureCode, "failureCode"), 60);
        String message = truncate(failureMessage == null ? "" : failureMessage, 500);
        Instant now = clock.instant();
        Instant completedAt = target.isTerminal() ? now : null;
        int updated = requestRepository.compareAndSetStatusWithFailure(
                correlationId, expected, target, code, message, now, completedAt);
        if (updated == 1) {
            IntegrationRequest current = requestRepository.findByCorrelationId(correlationId)
                    .orElseThrow(() -> new IllegalStateException(
                            "Updated integration request disappeared for " + correlationId));
            historyRepository.save(new IntegrationStatusHistory(
                    current, expected, target, reason, now));
            return new IntegrationTransitionResult(true, current);
        }
        IntegrationRequest current = requestRepository.findByCorrelationId(correlationId)
                .orElseThrow(() -> new IntegrationRequestNotFoundException(correlationId));
        return new IntegrationTransitionResult(false, current);
    }

    @Transactional(readOnly = true)
    public Optional<IntegrationRequest> findById(Long id) {
        if (id == null) {
            return Optional.empty();
        }
        return requestRepository.findById(id);
    }

    @Transactional(readOnly = true)
    public Optional<IntegrationRequest> findByCorrelationId(UUID correlationId) {
        if (correlationId == null) {
            return Optional.empty();
        }
        return requestRepository.findByCorrelationId(correlationId);
    }

    @Transactional(readOnly = true)
    public List<IntegrationStatusHistory> history(UUID correlationId) {
        if (correlationId == null) {
            return List.of();
        }
        return historyRepository.findByRequest_CorrelationIdOrderByChangedAtAscIdAsc(correlationId);
    }

    private String normalizePartnerCode(String partnerCode) {
        return requireText(partnerCode, "partnerCode").trim().toUpperCase(Locale.ROOT);
    }

    private String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    private String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
