package com.insurance.insurancemgmt.integration.web;

import com.insurance.insurancemgmt.claim.ClaimRepository;
import com.insurance.insurancemgmt.common.dto.ApiResponse;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorDetail;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequest;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatusHistory;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatusHistoryRepository;
import com.insurance.insurancemgmt.integration.web.dto.RequestStatusView;
import com.insurance.insurancemgmt.security.UserPrincipal;
import com.insurance.insurancemgmt.user.User;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Query endpoint for integration request status and timeline (M9).
 *
 * <p>Returns the current status, partner reference, failure details, and the
 * full transition history wrapped in the standard {@link ApiResponse}.
 * Accessible to ADMIN and AGENT roles, and to the CUSTOMER who owns the
 * request (recorded actor id or owner of the claim referenced by the stored
 * payload).</p>
 */
@RestController
@RequestMapping("/api/integration/requests")
@ConditionalOnProperty(name = "app.integration.enabled", havingValue = "true")
public class IntegrationStatusQueryController {

    private final IntegrationRequestRepository requestRepository;
    private final IntegrationStatusHistoryRepository historyRepository;
    private final ClaimRepository claimRepository;

    public IntegrationStatusQueryController(
            IntegrationRequestRepository requestRepository,
            IntegrationStatusHistoryRepository historyRepository,
            ClaimRepository claimRepository) {
        this.requestRepository = Objects.requireNonNull(requestRepository, "requestRepository");
        this.historyRepository = Objects.requireNonNull(historyRepository, "historyRepository");
        this.claimRepository = Objects.requireNonNull(claimRepository, "claimRepository");
    }

    @GetMapping("/{correlationId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'AGENT', 'CUSTOMER')")
    public ResponseEntity<ApiResponse<RequestStatusView>> getRequestStatus(
            @PathVariable("correlationId") UUID correlationId,
            Authentication authentication) {
        IntegrationRequest request = requestRepository.findByCorrelationId(correlationId)
                .orElseThrow(() -> new IntegrationException(
                        IntegrationErrorCode.PAYLOAD_INVALID,
                        "No integration request found for correlationId",
                        correlationId.toString(),
                        List.of(new IntegrationErrorDetail("correlationId", "unknown or orphan request"))));

        enforceReadAccess(request, authentication, correlationId.toString());

        List<IntegrationStatusHistory> history = historyRepository
                .findByRequest_CorrelationIdOrderByChangedAtAscIdAsc(correlationId);

        RequestStatusView view = new RequestStatusView(
                correlationId,
                request.getPartnerCode(),
                request.getMessageType(),
                request.getStatus(),
                request.getPartnerReference(),
                request.getFailureCode(),
                request.getFailureMessage(),
                request.getCreatedAt(),
                request.getUpdatedAt(),
                request.getCompletedAt(),
                history.stream()
                        .map(h -> new RequestStatusView.TimelineEntry(
                                h.getChangedAt(),
                                h.getPreviousStatus(),
                                h.getNewStatus(),
                                h.getReason()))
                        .toList()
        );

        return ResponseEntity.ok(ApiResponse.success("Integration request status retrieved", view));
    }

    private void enforceReadAccess(IntegrationRequest request, Authentication authentication,
                                   String correlationId) {
        if (authentication == null
                || !(authentication.getPrincipal() instanceof UserPrincipal principal)) {
            throw forbidden(correlationId);
        }
        User.Role role = principal.getRole();
        if (role == User.Role.ADMIN || role == User.Role.AGENT) {
            return;
        }
        if (role != User.Role.CUSTOMER) {
            throw forbidden(correlationId);
        }
        Long customerId = principal.getId();
        if (request.getActorId() != null && request.getActorId().equals(customerId)) {
            return;
        }
        String claimNumber = request.getRequestPayload() == null
                ? null : request.getRequestPayload().path("claimNumber").asText(null);
        if (claimNumber != null && !claimNumber.isBlank()) {
            boolean ownsClaim = claimRepository.findCustomerUserIdByClaimNumber(claimNumber)
                    .filter(customerId::equals)
                    .isPresent();
            if (ownsClaim) {
                return;
            }
        }
        throw forbidden(correlationId);
    }

    private IntegrationException forbidden(String correlationId) {
        return new IntegrationException(
                IntegrationErrorCode.IDENTITY_MISMATCH,
                "You are not allowed to view this integration request",
                correlationId,
                List.of(new IntegrationErrorDetail("correlationId",
                        "request does not belong to the authenticated customer")));
    }
}
