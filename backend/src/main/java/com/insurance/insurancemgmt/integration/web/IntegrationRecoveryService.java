package com.insurance.insurancemgmt.integration.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorDetail;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.metrics.IntegrationMetrics;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequest;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestService;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatus;
import com.insurance.insurancemgmt.security.UserPrincipal;
import com.insurance.insurancemgmt.user.User;
import com.insurance.insurancemgmt.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Admin recovery for failed, timed-out and dead-lettered integration requests
 * (M9). A retry/replay rebuilds a fresh, fully valid {@code CLAIM.SURVEY.REQUEST}
 * envelope (new correlation id, message id, timestamp and idempotency key) from
 * the stored payload and submits it through {@link SubmitClaimSurveyService} so
 * the partner is actually called again and the normal lifecycle/history/
 * idempotency records apply to the new request.
 */
public class IntegrationRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(IntegrationRecoveryService.class);
    private static final Set<String> ALLOWED_METADATA_SOURCES = Set.of(
            "CUSTOMER_PORTAL", "AGENT_PORTAL", "ADMIN_PORTAL", "INSURANCE_MS");

    private final IntegrationRequestRepository requestRepository;
    private final IntegrationRequestService requestService;
    private final SubmitClaimSurveyService submitClaimSurveyService;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final IntegrationMetrics metrics;

    public IntegrationRecoveryService(IntegrationRequestRepository requestRepository,
                                      IntegrationRequestService requestService,
                                      SubmitClaimSurveyService submitClaimSurveyService,
                                      UserRepository userRepository,
                                      ObjectMapper objectMapper,
                                      Clock clock) {
        this(requestRepository, requestService, submitClaimSurveyService,
                userRepository, objectMapper, clock, new IntegrationMetrics(null));
    }

    public IntegrationRecoveryService(IntegrationRequestRepository requestRepository,
                                      IntegrationRequestService requestService,
                                      SubmitClaimSurveyService submitClaimSurveyService,
                                      UserRepository userRepository,
                                      ObjectMapper objectMapper,
                                      Clock clock,
                                      IntegrationMetrics metrics) {
        this.requestRepository = Objects.requireNonNull(requestRepository, "requestRepository");
        this.requestService = Objects.requireNonNull(requestService, "requestService");
        this.submitClaimSurveyService = Objects.requireNonNull(
                submitClaimSurveyService, "submitClaimSurveyService");
        this.userRepository = Objects.requireNonNull(userRepository, "userRepository");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.metrics = metrics == null ? new IntegrationMetrics(null) : metrics;
    }

    /**
     * Re-submits a retryable request as a new integration request.
     *
     * @param correlationId  correlation id of the original request
     * @param currentAdmin   the authenticated admin performing the recovery
     *                       (used as the actor only if the original actor no
     *                       longer exists)
     */
    public RecoveryOutcome retry(UUID correlationId, Authentication currentAdmin) {
        Objects.requireNonNull(correlationId, "correlationId");
        long startedNanos = System.nanoTime();
        String[] partnerCode = {"unknown"};
        try {
            RecoveryOutcome outcome = doRetry(correlationId, currentAdmin, partnerCode);
            long elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L;
            metrics.recordRecovery(partnerCode[0], "success");
            log.info("event=integration_recovery_completed correlationId={} originalCorrelationId={} partnerCode={} status={} partnerReference={} durationMs={}",
                    outcome.newCorrelationId(), outcome.originalCorrelationId(),
                    partnerCode[0], outcome.status(), outcome.partnerReference(), elapsedMs);
            return outcome;
        } catch (IntegrationException ex) {
            long elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L;
            metrics.recordRecovery(partnerCode[0], "error");
            metrics.recordError("recovery", partnerCode[0], ex.getCode().name());
            log.warn("event=integration_recovery_failed originalCorrelationId={} partnerCode={} errorCode={} durationMs={} message={}",
                    correlationId, partnerCode[0], ex.getCode(), elapsedMs, ex.getMessage());
            throw ex;
        } catch (RuntimeException ex) {
            long elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L;
            metrics.recordRecovery(partnerCode[0], "error");
            metrics.recordError("recovery", partnerCode[0], IntegrationErrorCode.INTERNAL_ERROR.name());
            log.error("event=integration_recovery_failed originalCorrelationId={} partnerCode={} errorCode={} durationMs={} message={}",
                    correlationId, partnerCode[0], IntegrationErrorCode.INTERNAL_ERROR,
                    elapsedMs, ex.getMessage());
            throw ex;
        }
    }

    private RecoveryOutcome doRetry(UUID correlationId, Authentication currentAdmin,
                                    String[] partnerCode) {
        IntegrationRequest original = requestService.findByCorrelationId(correlationId)
                .orElseThrow(() -> new IntegrationException(
                        IntegrationErrorCode.PAYLOAD_INVALID,
                        "No integration request found for correlationId",
                        correlationId.toString(),
                        List.of(new IntegrationErrorDetail("correlationId", "unknown request"))));

        if (!isRetryable(original.getStatus())) {
            throw new IntegrationException(
                    IntegrationErrorCode.PAYLOAD_INVALID,
                    "Request is not in a retryable state",
                    correlationId.toString(),
                    List.of(new IntegrationErrorDetail("status",
                            "expected FAILED, TIMED_OUT, or DEAD_LETTERED, got "
                                    + original.getStatus())));
        }

        partnerCode[0] = original.getPartnerCode() == null ? "unknown" : original.getPartnerCode();
        UserPrincipal actor = resolveActor(original, currentAdmin);
        UUID newCorrelationId = UUID.randomUUID();
        UUID newMessageId = UUID.randomUUID();
        String newIdempotencyKey = "retry-" + UUID.randomUUID();
        ObjectNode envelope = buildEnvelope(original, actor, newCorrelationId,
                newMessageId, newIdempotencyKey);

        byte[] rawBody;
        try {
            rawBody = objectMapper.writeValueAsBytes(envelope);
        } catch (Exception ex) {
            throw new IntegrationException(
                    IntegrationErrorCode.PROCESSING_FAILED,
                    "Could not serialize retry envelope for correlationId " + correlationId,
                    newCorrelationId.toString());
        }

        Authentication actorAuthentication = new UsernamePasswordAuthenticationToken(
                actor, null, actor.getAuthorities());
        SubmitClaimSurveyService.SubmitOutcome outcome =
                submitClaimSurveyService.submit(rawBody, actorAuthentication);
        return new RecoveryOutcome(
                UUID.fromString(outcome.response().correlationId()),
                original.getCorrelationId(),
                outcome.response().status(),
                outcome.response().partnerReference(),
                outcome.status());
    }

    private UserPrincipal resolveActor(IntegrationRequest original, Authentication currentAdmin) {
        if (original.getActorId() != null) {
            Optional<User> originalActor = userRepository.findById(original.getActorId());
            if (originalActor.isPresent()) {
                return UserPrincipal.create(originalActor.get());
            }
        }
        if (currentAdmin != null && currentAdmin.getPrincipal() instanceof UserPrincipal principal) {
            return principal;
        }
        throw new IntegrationException(
                IntegrationErrorCode.IDENTITY_MISMATCH,
                "No actor is available to replay this integration request",
                original.getCorrelationId().toString());
    }

    private ObjectNode buildEnvelope(IntegrationRequest original,
                                     UserPrincipal actor,
                                     UUID correlationId,
                                     UUID messageId,
                                     String idempotencyKey) {
        ObjectNode root = objectMapper.createObjectNode();

        ObjectNode header = root.putObject("header");
        header.put("messageId", messageId.toString());
        header.put("correlationId", correlationId.toString());
        header.put("messageType", original.getMessageType());
        header.put("schemaVersion", original.getSchemaVersion());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        header.put("timestamp", DateTimeFormatter.ISO_INSTANT.format(now));
        header.put("source", "INSURANCE_MS");
        header.put("target", original.getPartnerCode());
        header.put("idempotencyKey", idempotencyKey);

        ObjectNode request = root.putObject("request");
        ObjectNode metadata = request.putObject("metadata");
        String metadataSource = original.getMetadataSource();
        if (metadataSource == null || !ALLOWED_METADATA_SOURCES.contains(metadataSource)) {
            metadataSource = "ADMIN_PORTAL";
        }
        metadata.put("source", metadataSource);
        metadata.put("company", original.getPartnerCode().toUpperCase(Locale.ROOT));
        ObjectNode actorNode = metadata.putObject("actor");
        actorNode.put("type", "USER");
        actorNode.put("id", Long.toString(actor.getId()));
        actorNode.put("role", actor.getRole().name());

        JsonNode storedPayload = original.getRequestPayload();
        request.set("payload", storedPayload == null
                ? objectMapper.createObjectNode()
                : storedPayload.deepCopy());
        return root;
    }

    private boolean isRetryable(IntegrationStatus status) {
        return status == IntegrationStatus.FAILED
                || status == IntegrationStatus.TIMED_OUT
                || status == IntegrationStatus.DEAD_LETTERED;
    }

    /**
     * Result of a retry/replay: the newly submitted request plus the original id.
     */
    public record RecoveryOutcome(
            UUID newCorrelationId,
            UUID originalCorrelationId,
            String status,
            String partnerReference,
            int httpStatus) {
    }
}
