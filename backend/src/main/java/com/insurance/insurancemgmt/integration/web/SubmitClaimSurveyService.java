package com.insurance.insurancemgmt.integration.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.insurance.insurancemgmt.integration.client.PartnerClient;
import com.insurance.insurancemgmt.integration.client.PartnerClientException;
import com.insurance.insurancemgmt.integration.client.PartnerSubmitResult;
import com.insurance.insurancemgmt.integration.config.IntegrationProperties;
import com.insurance.insurancemgmt.integration.config.Partner;
import com.insurance.insurancemgmt.integration.config.PartnerRegistry;
import com.insurance.insurancemgmt.integration.envelope.Actor;
import com.insurance.insurancemgmt.integration.envelope.ActorType;
import com.insurance.insurancemgmt.integration.envelope.EnvelopeHeader;
import com.insurance.insurancemgmt.integration.envelope.EnvelopeValidator;
import com.insurance.insurancemgmt.integration.envelope.IntegrationEnvelope;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorDetail;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.envelope.IntegrationMessageType;
import com.insurance.insurancemgmt.integration.envelope.PayloadHash;
import com.insurance.insurancemgmt.integration.persistence.IdempotencyKey;
import com.insurance.insurancemgmt.integration.persistence.IdempotencyService;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequest;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestService;
import com.insurance.insurancemgmt.integration.metrics.IntegrationMetrics;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatus;
import com.insurance.insurancemgmt.integration.persistence.IntegrationTransitionResult;
import com.insurance.insurancemgmt.integration.web.dto.SubmitClaimSurveyResponse;
import com.insurance.insurancemgmt.security.UserPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.Authentication;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Orchestrates the synchronous submit flow (M5, ADR-0004):
 * validate envelope &rarr; check identity/actor &rarr; idempotency
 * &rarr; persist request &rarr; call partner (signed, resilient)
 * &rarr; store partner reference and move to {@code AWAITING_CALLBACK}.
 *
 * <p>Every step outside the request creation and transition helpers uses its
 * own transaction boundary so the HTTP call to the partner never holds a
 * database transaction open. Failures after {@code SUBMITTED} persist
 * {@code FAILED} with the mapped contract error code and are also remembered
 * in the idempotency table so a same-key/same-payload retry replays the stored
 * outcome.</p>
 */
public class SubmitClaimSurveyService {

    private static final Logger log = LoggerFactory.getLogger(SubmitClaimSurveyService.class);

    private final EnvelopeValidator envelopeValidator;
    private final PartnerRegistry partnerRegistry;
    private final PartnerClient partnerClient;
    private final IntegrationRequestService requestService;
    private final IdempotencyService idempotencyService;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final int idempotencyExpirationDays;
    private final IntegrationMetrics metrics;

    public SubmitClaimSurveyService(EnvelopeValidator envelopeValidator,
                                    PartnerRegistry partnerRegistry,
                                    PartnerClient partnerClient,
                                    IntegrationRequestService requestService,
                                    IdempotencyService idempotencyService,
                                    ObjectMapper objectMapper,
                                    Clock clock,
                                    IntegrationProperties properties) {
        this(envelopeValidator, partnerRegistry, partnerClient, requestService,
                idempotencyService, objectMapper, clock, properties,
                new IntegrationMetrics(null));
    }

    public SubmitClaimSurveyService(EnvelopeValidator envelopeValidator,
                                    PartnerRegistry partnerRegistry,
                                    PartnerClient partnerClient,
                                    IntegrationRequestService requestService,
                                    IdempotencyService idempotencyService,
                                    ObjectMapper objectMapper,
                                    Clock clock,
                                    IntegrationProperties properties,
                                    IntegrationMetrics metrics) {
        this.envelopeValidator = Objects.requireNonNull(envelopeValidator, "envelopeValidator");
        this.partnerRegistry = Objects.requireNonNull(partnerRegistry, "partnerRegistry");
        this.partnerClient = Objects.requireNonNull(partnerClient, "partnerClient");
        this.requestService = Objects.requireNonNull(requestService, "requestService");
        this.idempotencyService = Objects.requireNonNull(idempotencyService, "idempotencyService");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.idempotencyExpirationDays = Objects.requireNonNull(properties, "properties")
                .resilience().idempotencyExpirationDays();
        this.metrics = metrics == null ? new IntegrationMetrics(null) : metrics;
    }

    public SubmitOutcome submit(byte[] rawBody, Authentication authentication) {
        long startedNanos = System.nanoTime();
        String[] partnerCode = {"unknown"};
        try {
            SubmitOutcome outcome = doSubmit(rawBody, authentication, partnerCode);
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startedNanos);
            metrics.recordSubmit(partnerCode[0], "success", elapsed);
            log.info("event=integration_submit_completed correlationId={} partnerCode={} status={} partnerReference={} durationMs={}",
                    outcome.response().correlationId(), partnerCode[0],
                    outcome.response().status(), outcome.response().partnerReference(),
                    elapsed.toMillis());
            return outcome;
        } catch (IntegrationException ex) {
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startedNanos);
            metrics.recordSubmit(partnerCode[0], "error", elapsed);
            metrics.recordError("submit", partnerCode[0], ex.getCode().name());
            log.warn("event=integration_submit_failed correlationId={} partnerCode={} errorCode={} durationMs={} message={}",
                    ex.getCorrelationId(), partnerCode[0], ex.getCode(),
                    elapsed.toMillis(), ex.getMessage());
            throw ex;
        } catch (RuntimeException ex) {
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startedNanos);
            metrics.recordSubmit(partnerCode[0], "error", elapsed);
            metrics.recordError("submit", partnerCode[0], IntegrationErrorCode.INTERNAL_ERROR.name());
            log.error("event=integration_submit_failed correlationId=unknown partnerCode={} errorCode={} durationMs={} message={}",
                    partnerCode[0], IntegrationErrorCode.INTERNAL_ERROR, elapsed.toMillis(),
                    ex.getMessage());
            throw ex;
        }
    }

    private SubmitOutcome doSubmit(byte[] rawBody, Authentication authentication,
                                   String[] partnerCodeHolder) {
        IntegrationEnvelope envelope = envelopeValidator.validate(
                rawBody == null ? new byte[0] : rawBody);
        EnvelopeHeader header = envelope.header();
        String correlationId = header.correlationId().toString();

        if (!IntegrationMessageType.CLAIM_SURVEY_REQUEST.wireName().equals(header.messageType())) {
            throw new IntegrationException(
                    IntegrationErrorCode.UNKNOWN_MESSAGE_TYPE,
                    "Endpoint accepts only CLAIM.SURVEY.REQUEST envelopes",
                    correlationId,
                    List.of(new IntegrationErrorDetail("header.messageType",
                            "expected CLAIM.SURVEY.REQUEST")));
        }

        Partner partner = partnerRegistry.requireEnabled(header.target());
        String partnerCode = partner.getCode();
        partnerCodeHolder[0] = partnerCode;
        verifyCompany(envelope, partnerCode, correlationId);
        UserPrincipal principal = verifyActor(envelope, authentication, correlationId);

        String requestHash = payloadHash(envelope);
        IdempotencyService.IdempotencyOutcome idempotency = idempotencyService.evaluate(
                partnerCode, header.idempotencyKey(), requestHash);
        if (idempotency.replay()) {
            return replay(idempotency.record());
        }

        IntegrationRequest request;
        try {
            request = requestService.createRequest(
                    header.correlationId(),
                    header.messageId(),
                    partnerCode,
                    header.messageType(),
                    header.schemaVersion(),
                    header.idempotencyKey(),
                    objectMapper.valueToTree(envelope.request().payload()),
                    null,
                    principal.getId(),
                    principal.getRole().name(),
                    envelope.request().metadata().source());
        } catch (DataIntegrityViolationException duplicate) {
            throw new IntegrationException(
                    IntegrationErrorCode.DUPLICATE_REQUEST,
                    "An integration request with this correlationId already exists",
                    correlationId,
                    List.of(new IntegrationErrorDetail("header.correlationId",
                            "correlationId has already been used")));
        }

        requestService.transition(header.correlationId(), IntegrationStatus.RECEIVED,
                IntegrationStatus.VALIDATED, "Envelope validated");
        requestService.transition(header.correlationId(), IntegrationStatus.VALIDATED,
                IntegrationStatus.SUBMITTED, "Submitting signed request to partner " + partnerCode);

        String signingSecret = partnerRegistry
                .secretFor(partnerCode, partner.getActiveKeyId())
                .orElse(null);
        try {
            PartnerSubmitResult result = partnerClient.submit(
                    partner, partner.getActiveKeyId(), signingSecret,
                    rawBody == null ? new byte[0] : rawBody, header.correlationId());
            IntegrationTransitionResult transitioned = requestService.transitionWithPartnerReference(
                    header.correlationId(), IntegrationStatus.SUBMITTED,
                    IntegrationStatus.AWAITING_CALLBACK, result.partnerReference(),
                    "Partner accepted request");
            if (!transitioned.applied()) {
                throw new IllegalStateException(
                        "Request was not in SUBMITTED state while awaiting partner response");
            }
            SubmitClaimSurveyResponse response = new SubmitClaimSurveyResponse(
                    correlationId,
                    IntegrationStatus.AWAITING_CALLBACK.name(),
                    result.partnerReference());
            Instant createdAt = clock.instant();
            idempotencyService.remember(
                    partnerCode,
                    header.idempotencyKey(),
                    requestHash,
                    request.getId(),
                    objectMapper.valueToTree(response),
                    202,
                    expiresAt(createdAt),
                    createdAt);
            return new SubmitOutcome(response, 202);
        } catch (PartnerClientException ex) {
            IntegrationErrorCode code = ex.getCode();
            String message = ex.getMessage();
            requestService.transitionWithFailure(
                    header.correlationId(), IntegrationStatus.SUBMITTED, IntegrationStatus.FAILED,
                    code.name(), message, "Partner submit failed: " + code.name());
            rememberFailure(partnerCode, header.idempotencyKey(), requestHash,
                    request.getId(), code, message, correlationId);
            throw new IntegrationException(code, message, correlationId);
        }
    }

    private void verifyCompany(IntegrationEnvelope envelope, String partnerCode, String correlationId) {
        String company = envelope.request().metadata().company();
        if (company == null || !company.equalsIgnoreCase(partnerCode)) {
            throw new IntegrationException(
                    IntegrationErrorCode.IDENTITY_MISMATCH,
                    "Envelope metadata.company does not match the target partner",
                    correlationId,
                    List.of(new IntegrationErrorDetail("request.metadata.company",
                            "must match the target partner")));
        }
    }

    private UserPrincipal verifyActor(IntegrationEnvelope envelope, Authentication authentication,
                                      String correlationId) {
        if (authentication == null || !(authentication.getPrincipal() instanceof UserPrincipal principal)) {
            throw new IntegrationException(
                    IntegrationErrorCode.IDENTITY_MISMATCH,
                    "Authenticated user principal is required",
                    correlationId);
        }
        Actor actor = envelope.request().metadata().actor();
        boolean matches = actor != null
                && actor.type() == ActorType.USER
                && String.valueOf(principal.getId()).equals(actor.id())
                && (actor.role() == null
                || principal.getRole().name().equals(actor.role().toUpperCase(Locale.ROOT)));
        if (!matches) {
            throw new IntegrationException(
                    IntegrationErrorCode.IDENTITY_MISMATCH,
                    "Envelope actor does not match the authenticated user",
                    correlationId,
                    List.of(new IntegrationErrorDetail("request.metadata.actor",
                            "must match the authenticated user id and role")));
        }
        return principal;
    }

    private String payloadHash(IntegrationEnvelope envelope) {
        try {
            byte[] payloadBytes = objectMapper.writeValueAsBytes(envelope.request().payload());
            return PayloadHash.sha256Hex(payloadBytes);
        } catch (JsonProcessingException ex) {
            throw new IntegrationException(
                    IntegrationErrorCode.INTERNAL_ERROR,
                    "Could not hash request payload",
                    envelope.header().correlationId().toString());
        }
    }

    private SubmitOutcome replay(IdempotencyKey record) {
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
        SubmitClaimSurveyResponse response = new SubmitClaimSurveyResponse(
                snapshot.path("correlationId").asText(),
                snapshot.path("status").asText(IntegrationStatus.AWAITING_CALLBACK.name()),
                snapshot.path("partnerReference").asText());
        int status = record.getResponseStatus() == null ? 202 : record.getResponseStatus();
        return new SubmitOutcome(response, status);
    }

    private void rememberFailure(String partnerCode, String idempotencyKey, String requestHash,
                                 Long requestId, IntegrationErrorCode code, String message,
                                 String correlationId) {
        Instant createdAt = clock.instant();
        JsonNode snapshot = objectMapper.createObjectNode()
                .put("errorCode", code.name())
                .put("errorMessage", message == null ? code.name() : message)
                .put("correlationId", correlationId);
        idempotencyService.remember(
                partnerCode, idempotencyKey, requestHash, requestId,
                snapshot, code.httpStatus(), expiresAt(createdAt), createdAt);
    }

    private java.time.Instant expiresAt(Instant createdAt) {
        return createdAt.plus(idempotencyExpirationDays, ChronoUnit.DAYS);
    }

    /**
     * Outcome of a submit: the response data and the HTTP status to return
     * (the stored status on an idempotent replay).
     */
    public record SubmitOutcome(SubmitClaimSurveyResponse response, int status) {
    }
}
