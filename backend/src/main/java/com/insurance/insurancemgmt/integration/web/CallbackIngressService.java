package com.insurance.insurancemgmt.integration.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.insurance.insurancemgmt.integration.envelope.EnvelopeHeader;
import com.insurance.insurancemgmt.integration.envelope.EnvelopeValidator;
import com.insurance.insurancemgmt.integration.envelope.IntegrationEnvelope;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorDetail;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.envelope.IntegrationMessageType;
import com.insurance.insurancemgmt.integration.envelope.PayloadHash;
import com.insurance.insurancemgmt.integration.metrics.IntegrationMetrics;
import com.insurance.insurancemgmt.integration.persistence.IdempotencyService;
import com.insurance.insurancemgmt.integration.persistence.IntegrationMessageService;
import com.insurance.insurancemgmt.integration.security.PartnerPrincipal;
import com.insurance.insurancemgmt.integration.web.dto.CallbackResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * Orchestrates the callback ingress flow (M7, ADR-0004):
 * validate &rarr; dedupe &rarr; persist raw message &rarr; semantic checks
 * &rarr; apply state transition &rarr; return response.
 *
 * <p>Architecture follows the transactional split:</p>
 * <ul>
 *   <li>{@link #handleCallback(byte[], Authentication)} - non-transactional
 *     orchestrator: validates, dedupes, and delegates to the transaction
 *     service.</li>
 *   <li>{@link CallbackTransactionService} - separate bean with
 *     {@code @Transactional(REQUIRES_NEW)} for persisting message + idempotency
 *     + transitions atomically.</li>
 *   <li>{@link CallbackRejectionRecorder} - separate bean with its own
 *     transaction for best-effort audit recording of rejected inbound
 *     messages.</li>
 * </ul>
 */
public class CallbackIngressService {

    private static final Logger log = LoggerFactory.getLogger(CallbackIngressService.class);

    private final EnvelopeValidator envelopeValidator;
    private final CallbackTransactionService transactionService;
    private final IdempotencyService idempotencyService;
    private final IntegrationMessageService messageService;
    private final ObjectMapper objectMapper;
    private final CallbackRejectionRecorder rejectionRecorder;
    private final IntegrationMetrics metrics;

    public CallbackIngressService(EnvelopeValidator envelopeValidator,
                                  CallbackTransactionService transactionService,
                                  IdempotencyService idempotencyService,
                                  IntegrationMessageService messageService,
                                  ObjectMapper objectMapper,
                                  CallbackRejectionRecorder rejectionRecorder) {
        this(envelopeValidator, transactionService, idempotencyService,
                messageService, objectMapper, rejectionRecorder,
                new IntegrationMetrics(null));
    }

    public CallbackIngressService(EnvelopeValidator envelopeValidator,
                                  CallbackTransactionService transactionService,
                                  IdempotencyService idempotencyService,
                                  IntegrationMessageService messageService,
                                  ObjectMapper objectMapper,
                                  CallbackRejectionRecorder rejectionRecorder,
                                  IntegrationMetrics metrics) {
        this.envelopeValidator = Objects.requireNonNull(envelopeValidator, "envelopeValidator");
        this.transactionService = Objects.requireNonNull(transactionService, "transactionService");
        this.idempotencyService = Objects.requireNonNull(idempotencyService, "idempotencyService");
        this.messageService = Objects.requireNonNull(messageService, "messageService");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.rejectionRecorder = Objects.requireNonNull(rejectionRecorder, "rejectionRecorder");
        this.metrics = metrics == null ? new IntegrationMetrics(null) : metrics;
    }

    /**
     * Handles a partner callback envelope (M7). Non-transactional orchestrator.
     *
     * @param rawBody        exact raw callback body bytes
     * @param authentication Spring authentication from the partner security
     *                       chain (established by {@code PartnerAuthenticationFilter})
     * @return callback response and HTTP status
     */
    public CallbackOutcome handleCallback(byte[] rawBody, Authentication authentication) {
        long startedNanos = System.nanoTime();
        String partnerCode = partnerCodeOrUnknown(authentication);
        try {
            CallbackOutcome outcome = doHandleCallback(rawBody, authentication);
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startedNanos);
            metrics.recordCallback(partnerCode, outcome.status() == 200 ? "success" : "error", elapsed);
            log.info("event=integration_callback_completed correlationId={} partnerCode={} status={} httpStatus={} durationMs={}",
                    outcome.response() == null ? null : outcome.response().correlationId(),
                    partnerCode,
                    outcome.response() == null ? null : outcome.response().status(),
                    outcome.status(), elapsed.toMillis());
            return outcome;
        } catch (IntegrationException ex) {
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startedNanos);
            metrics.recordCallback(partnerCode, "error", elapsed);
            metrics.recordError("callback", partnerCode, ex.getCode().name());
            log.warn("event=integration_callback_failed correlationId={} partnerCode={} errorCode={} durationMs={} message={}",
                    ex.getCorrelationId(), partnerCode, ex.getCode(),
                    elapsed.toMillis(), ex.getMessage());
            throw ex;
        } catch (RuntimeException ex) {
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startedNanos);
            metrics.recordCallback(partnerCode, "error", elapsed);
            metrics.recordError("callback", partnerCode, IntegrationErrorCode.INTERNAL_ERROR.name());
            log.error("event=integration_callback_failed correlationId=unknown partnerCode={} errorCode={} durationMs={} message={}",
                    partnerCode, IntegrationErrorCode.INTERNAL_ERROR, elapsed.toMillis(),
                    ex.getMessage());
            throw ex;
        }
    }

    private CallbackOutcome doHandleCallback(byte[] rawBody, Authentication authentication) {
        IntegrationEnvelope envelope = envelopeValidator.validate(
                rawBody == null ? new byte[0] : rawBody);
        EnvelopeHeader header = envelope.header();
        String correlationId = header.correlationId().toString();
        String partnerCode = extractPartnerCode(authentication);

        try {
            if (!IntegrationMessageType.CLAIM_SURVEY_RESULT.wireName().equals(header.messageType())) {
                throw new IntegrationException(
                        IntegrationErrorCode.UNKNOWN_MESSAGE_TYPE,
                        "Endpoint accepts only CLAIM.SURVEY.RESULT envelopes",
                        correlationId,
                        List.of(new IntegrationErrorDetail("header.messageType",
                                "expected CLAIM.SURVEY.RESULT")));
            }

            // Message-level dedupe: same (partner_code, message_id) must not be
            // processed twice (ADR-0006). Fast path check; the database unique
            // constraint is the final guard inside the transaction.
            if (messageService.isDuplicate(partnerCode, header.messageId())) {
                return new CallbackOutcome(
                        new CallbackResponse(correlationId, "DUPLICATE", null), 200);
            }

            // Idempotency: same key + same payload replays stored snapshot.
            String requestHash = hashPayload(envelope);
            IdempotencyService.IdempotencyOutcome idempotency = idempotencyService.evaluate(
                    partnerCode, header.idempotencyKey(), requestHash);
            if (idempotency.replay()) {
                return transactionService.replayStoredIdempotency(
                        idempotency.record(), correlationId);
            }

            // Delegate all persistence and state transitions to a transactional
            // bean so message + idempotency + transitions commit atomically.
            return transactionService.applyTransactionally(
                    partnerCode, envelope, header, correlationId,
                    requestHash, rawBody, (CallbackTransactionService.AuthenticationInfo) null);
        } catch (IntegrationException ex) {
            recordRejectionQuietly(partnerCode, envelope, ex, rawBody);
            throw ex;
        }
    }

    private void recordRejectionQuietly(String partnerCode, IntegrationEnvelope envelope,
                                        IntegrationException rejection, byte[] rawBody) {
        try {
            rejectionRecorder.recordRejection(partnerCode, envelope, rejection, rawBody);
        } catch (Exception ignored) {
            // Best-effort audit recording; must never mask the original rejection.
        }
    }

    private String extractPartnerCode(Authentication authentication) {
        Object principal = authentication == null ? null
                : authentication.getPrincipal();
        if (principal instanceof PartnerPrincipal pp) {
            return pp.partnerCode();
        }
        throw new IntegrationException(
                IntegrationErrorCode.IDENTITY_MISMATCH,
                "Authenticated partner principal is required",
                null);
    }

    private String partnerCodeOrUnknown(Authentication authentication) {
        Object principal = authentication == null ? null
                : authentication.getPrincipal();
        return principal instanceof PartnerPrincipal pp ? pp.partnerCode() : "unknown";
    }

    private String hashPayload(IntegrationEnvelope envelope) {
        try {
            return PayloadHash.sha256Hex(
                    objectMapper.writeValueAsBytes(envelope.request().payload()));
        } catch (JsonProcessingException ex) {
            throw new IntegrationException(
                    IntegrationErrorCode.INTERNAL_ERROR,
                    "Could not hash request payload",
                    envelope.header().correlationId().toString());
        }
    }

    /**
     * Outcome of a callback: the response data and the HTTP status to return.
     */
    public record CallbackOutcome(CallbackResponse response, int status) {
    }
}
