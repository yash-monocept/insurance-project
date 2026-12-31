package com.insurance.insurancemgmt.integration.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.insurance.insurancemgmt.integration.client.SurveyResultOutcome;
import com.insurance.insurancemgmt.integration.client.xbank.XBankMapper;
import com.insurance.insurancemgmt.integration.envelope.ClaimSurveyResultPayload;
import com.insurance.insurancemgmt.integration.envelope.EnvelopeHeader;
import com.insurance.insurancemgmt.integration.envelope.IntegrationEnvelope;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorDetail;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.persistence.IdempotencyKey;
import com.insurance.insurancemgmt.integration.persistence.IdempotencyService;
import com.insurance.insurancemgmt.integration.persistence.IntegrationMessageService;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequest;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestService;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatus;
import com.insurance.insurancemgmt.integration.persistence.IntegrationTransitionResult;
import com.insurance.insurancemgmt.integration.web.dto.CallbackResponse;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Transactional callback application boundary (M7/M9, ADR-0004/ADR-0006).
 *
 * <p>This is a separate bean so Spring's proxy applies
 * {@link Propagation#REQUIRES_NEW} when {@link CallbackIngressService}
 * delegates to it; keeping the boundary in a separate class avoids the
 * self-invocation problem where the annotation would be bypassed.</p>
 *
 * <p>Persists the raw inbound message, applies the semantic checks and state
 * transitions, remembers the idempotency snapshot and returns the callback
 * response atomically.</p>
 */
public class CallbackTransactionService {

    private final XBankMapper xbankMapper;
    private final IntegrationRequestService requestService;
    private final IdempotencyService idempotencyService;
    private final IntegrationMessageService messageService;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final int idempotencyExpirationDays;

    public CallbackTransactionService(XBankMapper xbankMapper,
                                      IntegrationRequestService requestService,
                                      IdempotencyService idempotencyService,
                                      IntegrationMessageService messageService,
                                      ObjectMapper objectMapper,
                                      Clock clock,
                                      int idempotencyExpirationDays) {
        this.xbankMapper = Objects.requireNonNull(xbankMapper, "xbankMapper");
        this.requestService = Objects.requireNonNull(requestService, "requestService");
        this.idempotencyService = Objects.requireNonNull(idempotencyService, "idempotencyService");
        this.messageService = Objects.requireNonNull(messageService, "messageService");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (idempotencyExpirationDays <= 0) {
            throw new IllegalArgumentException("idempotencyExpirationDays must be positive");
        }
        this.idempotencyExpirationDays = idempotencyExpirationDays;
    }

    /**
     * Applies a validated, non-duplicate callback in its own transaction.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public CallbackIngressService.CallbackOutcome applyTransactionally(
            String partnerCode,
            IntegrationEnvelope envelope,
            EnvelopeHeader header,
            String correlationId,
            String requestHash,
            byte[] rawBody,
            AuthenticationInfo ignoredAuthentication) {
        Objects.requireNonNull(header, "header");
        Objects.requireNonNull(correlationId, "correlationId");

        Instant now = clock.instant();
        UUID correlationUuid = UUID.fromString(correlationId);

        // 1. Persist raw inbound message. The unique (partner_code, message_id)
        // constraint is the final guard against duplicate redelivery.
        JsonNode rawPayload;
        try {
            rawPayload = objectMapper.readTree(rawBody);
        } catch (Exception ex) {
            throw new IntegrationException(
                    IntegrationErrorCode.INVALID_ENVELOPE,
                    "Callback body is not valid JSON",
                    correlationId);
        }
        try {
            messageService.recordInbound(partnerCode, envelope, rawPayload);
        } catch (DataIntegrityViolationException duplicate) {
            return new CallbackIngressService.CallbackOutcome(
                    new CallbackResponse(correlationId, "DUPLICATE", null), 200);
        }

        // 2. Re-check idempotency inside the transaction (defensive).
        IdempotencyService.IdempotencyOutcome idempotency = idempotencyService.evaluate(
                partnerCode, header.idempotencyKey(), requestHash);
        if (idempotency.replay()) {
            return replayStoredIdempotency(idempotency.record(), correlationId);
        }

        // 3. Load the integration request.
        IntegrationRequest request = requestService
                .findByCorrelationId(correlationUuid)
                .orElseThrow(() -> new IntegrationException(
                        IntegrationErrorCode.PAYLOAD_INVALID,
                        "No integration request found for correlationId",
                        correlationId,
                        List.of(new IntegrationErrorDetail("header.correlationId",
                                "unknown or orphan callback"))));

        // 4. Semantic checks.
        verifyCausation(header, request, correlationId);
        verifyPartnerCode(partnerCode, request, correlationId);
        verifyClaimNumber(envelope, request, correlationId);
        verifyPartnerReference(envelope, request, correlationId);
        verifyAwaitingState(request, correlationId);

        // 5. Map partner payload to internal outcome.
        ClaimSurveyResultPayload payload =
                (ClaimSurveyResultPayload) envelope.request().payload();
        SurveyResultOutcome outcome = xbankMapper.toSurveyResultOutcome(payload);

        // 6. Apply state transitions.
        if (outcome.status() == SurveyResultOutcome.Status.COMPLETED) {
            applyTransition(correlationUuid, IntegrationStatus.AWAITING_CALLBACK,
                    IntegrationStatus.CALLBACK_RECEIVED, "Callback received",
                    correlationId);
            applyTransition(correlationUuid, IntegrationStatus.CALLBACK_RECEIVED,
                    IntegrationStatus.APPLIED, "Survey completed",
                    correlationId);
            applyTransition(correlationUuid, IntegrationStatus.APPLIED,
                    IntegrationStatus.COMPLETED, "Survey applied",
                    correlationId);
        } else {
            applyTransition(correlationUuid, IntegrationStatus.AWAITING_CALLBACK,
                    IntegrationStatus.CALLBACK_RECEIVED, "Callback received",
                    correlationId);
            String failureReason = outcome.failureReason() == null
                    ? "unknown" : outcome.failureReason();
            IntegrationTransitionResult failed = requestService.transitionWithFailure(
                    correlationUuid, IntegrationStatus.CALLBACK_RECEIVED,
                    IntegrationStatus.FAILED, "SURVEY_FAILED", failureReason,
                    "Survey failed");
            if (!failed.applied()) {
                throw new IntegrationException(
                        IntegrationErrorCode.DUPLICATE_REQUEST,
                        "Transition CALLBACK_RECEIVED -> FAILED already applied",
                        correlationId);
            }
        }

        // 7. Reload the request to get the current status after transitions.
        IntegrationRequest updated = requestService
                .findByCorrelationId(correlationUuid).orElseThrow();

        // 8. Remember idempotency snapshot.
        CallbackResponse response = new CallbackResponse(
                correlationId,
                updated.getStatus().name(),
                outcome.partnerReference());
        JsonNode snapshot = objectMapper.valueToTree(response);
        idempotencyService.remember(
                partnerCode,
                header.idempotencyKey(),
                requestHash,
                request.getId(),
                snapshot,
                200,
                now.plus(idempotencyExpirationDays, ChronoUnit.DAYS));

        return new CallbackIngressService.CallbackOutcome(response, 200);
    }

    /**
     * Compatibility overload used by direct callers that still pass the Spring
     * Authentication from the partner chain; it is not needed for persistence.
     */
    public CallbackIngressService.CallbackOutcome applyTransactionally(
            String partnerCode,
            IntegrationEnvelope envelope,
            EnvelopeHeader header,
            String correlationId,
            String requestHash,
            byte[] rawBody,
            org.springframework.security.core.Authentication authentication) {
        return applyTransactionally(partnerCode, envelope, header, correlationId,
                requestHash, rawBody, AuthenticationInfo.from(authentication));
    }

    /**
     * Compatibility overload without any authentication marker.
     */
    public CallbackIngressService.CallbackOutcome applyTransactionally(
            String partnerCode,
            IntegrationEnvelope envelope,
            EnvelopeHeader header,
            String correlationId,
            String requestHash,
            byte[] rawBody) {
        return applyTransactionally(partnerCode, envelope, header, correlationId,
                requestHash, rawBody, (AuthenticationInfo) null);
    }

    CallbackIngressService.CallbackOutcome replayStoredIdempotency(IdempotencyKey record,
                                                                   String correlationId) {
        JsonNode snapshot = record.getResponseSnapshot();
        if (snapshot == null) {
            throw new IntegrationException(
                    IntegrationErrorCode.PROCESSING_FAILED,
                    "Stored idempotency response snapshot is missing",
                    (String) null);
        }
        if (snapshot.hasNonNull("errorCode")) {
            IntegrationErrorCode code = IntegrationErrorCode.fromWireOrInternal(
                    snapshot.path("errorCode").asText());
            throw new IntegrationException(
                    code,
                    snapshot.path("errorMessage").asText(code.name()),
                    snapshot.path("correlationId").asText(null));
        }
        CallbackResponse response = new CallbackResponse(
                snapshot.path("correlationId").asText(correlationId),
                snapshot.path("status").asText(),
                snapshot.path("partnerReference").asText(null));
        int status = record.getResponseStatus() == null ? 200 : record.getResponseStatus();
        return new CallbackIngressService.CallbackOutcome(response, status);
    }

    private void applyTransition(UUID correlationId,
                                 IntegrationStatus expected,
                                 IntegrationStatus target,
                                 String reason, String correlationIdStr) {
        IntegrationTransitionResult result = requestService.transition(
                correlationId, expected, target, reason);
        if (!result.applied()) {
            throw new IntegrationException(
                    IntegrationErrorCode.DUPLICATE_REQUEST,
                    "Transition " + expected + " -> " + target +
                            " already applied",
                    correlationIdStr);
        }
    }

    private void verifyCausation(EnvelopeHeader header,
                                 IntegrationRequest request,
                                 String correlationId) {
        UUID causationId = header.causationId();
        if (causationId == null || !causationId.equals(request.getRequestMessageId())) {
            throw new IntegrationException(
                    IntegrationErrorCode.PAYLOAD_INVALID,
                    "causationId does not match the originating request messageId",
                    correlationId,
                    List.of(new IntegrationErrorDetail("header.causationId",
                            "must point at the request messageId")));
        }
    }

    private void verifyPartnerCode(String partnerCode,
                                   IntegrationRequest request,
                                   String correlationId) {
        if (!partnerCode.equalsIgnoreCase(request.getPartnerCode())) {
            throw new IntegrationException(
                    IntegrationErrorCode.IDENTITY_MISMATCH,
                    "Callback partner does not match the request partner",
                    correlationId);
        }
    }

    private void verifyClaimNumber(IntegrationEnvelope envelope,
                                   IntegrationRequest request,
                                   String correlationId) {
        ClaimSurveyResultPayload payload =
                (ClaimSurveyResultPayload) envelope.request().payload();
        String storedClaimNumber = claimNumberFromRequest(request);
        if (!payload.claimNumber().equals(storedClaimNumber)) {
            throw new IntegrationException(
                    IntegrationErrorCode.PAYLOAD_INVALID,
                    "Callback claimNumber does not match the request payload",
                    correlationId);
        }
    }

    private String claimNumberFromRequest(IntegrationRequest request) {
        try {
            return request.getRequestPayload().path("claimNumber").asText();
        } catch (Exception ex) {
            return null;
        }
    }

    private void verifyPartnerReference(IntegrationEnvelope envelope,
                                        IntegrationRequest request,
                                        String correlationId) {
        ClaimSurveyResultPayload payload =
                (ClaimSurveyResultPayload) envelope.request().payload();
        String storedRef = request.getPartnerReference();
        if (storedRef != null && !storedRef.isEmpty()
                && !storedRef.equals(payload.partnerReference())) {
            throw new IntegrationException(
                    IntegrationErrorCode.IDENTITY_MISMATCH,
                    "Callback partnerReference does not match the stored reference",
                    correlationId);
        }
    }

    private void verifyAwaitingState(IntegrationRequest request,
                                     String correlationId) {
        IntegrationStatus status = request.getStatus();
        if (status != IntegrationStatus.AWAITING_CALLBACK
                && status != IntegrationStatus.CALLBACK_RECEIVED) {
            throw new IntegrationException(
                    IntegrationErrorCode.PAYLOAD_INVALID,
                    "Request is not in a callback-accepting state",
                    correlationId,
                    List.of(new IntegrationErrorDetail("status",
                            "expected AWAITING_CALLBACK or CALLBACK_RECEIVED, got "
                                    + status)));
        }
    }

    /** Marker that keeps the transaction API decoupled from Spring Security. */
    public record AuthenticationInfo(String principalName) {
        static AuthenticationInfo from(org.springframework.security.core.Authentication authentication) {
            if (authentication == null) {
                return null;
            }
            return new AuthenticationInfo(String.valueOf(authentication.getName()));
        }
    }
}
