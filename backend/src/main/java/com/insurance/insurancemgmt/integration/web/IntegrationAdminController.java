package com.insurance.insurancemgmt.integration.web;

import com.insurance.insurancemgmt.common.dto.ApiResponse;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequest;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatus;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Admin operations for integration request recovery (M9).
 *
 * <p>Endpoints are restricted to {@code ADMIN}: list dead-lettered/failed/
 * timed-out requests, retry a failed or timed-out request, and replay a
 * dead-lettered one. Retry/replay actually re-submits the request through the
 * normal submit pipeline rather than only copying a database row.</p>
 */
@RestController
@RequestMapping("/api/admin/integration")
@ConditionalOnProperty(name = "app.integration.enabled", havingValue = "true")
public class IntegrationAdminController {

    private static final List<IntegrationStatus> DLQ_STATUSES = List.of(
            IntegrationStatus.DEAD_LETTERED,
            IntegrationStatus.FAILED,
            IntegrationStatus.TIMED_OUT);

    private final IntegrationRequestRepository requestRepository;
    private final IntegrationRecoveryService recoveryService;

    public IntegrationAdminController(IntegrationRequestRepository requestRepository,
                                      IntegrationRecoveryService recoveryService) {
        this.requestRepository = Objects.requireNonNull(requestRepository, "requestRepository");
        this.recoveryService = Objects.requireNonNull(recoveryService, "recoveryService");
    }

    /**
     * Retries a request that is in a terminal non-success state
     * ({@code FAILED}, {@code TIMED_OUT}, or {@code DEAD_LETTERED}) by
     * re-submitting the same payload as a new integration request with a new
     * correlation id.
     */
    @PostMapping("/retry/{correlationId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<RetryResponse>> retry(
            @PathVariable("correlationId") UUID correlationId,
            Authentication authentication) {
        IntegrationRecoveryService.RecoveryOutcome outcome =
                recoveryService.retry(correlationId, authentication);
        RetryResponse response = new RetryResponse(
                outcome.newCorrelationId(), outcome.originalCorrelationId(),
                outcome.status(), outcome.partnerReference());
        return ResponseEntity.ok(ApiResponse.success("Request retried", response));
    }

    /**
     * Lists integration requests in a dead-lettered, failed or timed-out state
     * that are candidates for admin replay or retry, newest update first.
     */
    @GetMapping("/dlq")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<List<DlqEntry>>> listDeadLetter() {
        List<DlqEntry> entries = requestRepository.findByStatusIn(DLQ_STATUSES).stream()
                .sorted(Comparator.comparing(
                        IntegrationRequest::getUpdatedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .map(req -> new DlqEntry(
                        req.getCorrelationId(),
                        req.getPartnerCode(),
                        req.getMessageType(),
                        req.getStatus(),
                        req.getFailureCode(),
                        req.getFailureMessage(),
                        req.getUpdatedAt(),
                        req.getCompletedAt()))
                .toList();
        return ResponseEntity.ok(
                ApiResponse.success("Dead-lettered requests listed", entries));
    }

    /**
     * Replays a dead-lettered request by re-submitting the same payload as a
     * new integration request with a fresh correlation id.
     */
    @PostMapping("/dlq/replay/{correlationId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<RetryResponse>> replayDeadLetter(
            @PathVariable("correlationId") UUID correlationId,
            Authentication authentication) {
        return retry(correlationId, authentication);
    }

    /**
     * Entry describing a dead-lettered or failed request for admin review.
     */
    public record DlqEntry(
            UUID correlationId,
            String partnerCode,
            String messageType,
            IntegrationStatus status,
            String failureCode,
            String failureMessage,
            Instant updatedAt,
            Instant completedAt) {
    }

    /**
     * Response for a retry operation, containing the new and original
     * correlation ids plus the new request's status/partner reference.
     */
    public record RetryResponse(
            UUID newCorrelationId,
            UUID originalCorrelationId,
            String status,
            String partnerReference) {
    }
}
