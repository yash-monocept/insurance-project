package com.insurance.insurancemgmt.integration.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.insurance.insurancemgmt.claim.ClaimRepository;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequest;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatus;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatusHistory;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatusHistoryRepository;
import com.insurance.insurancemgmt.integration.web.dto.RequestStatusView;
import com.insurance.insurancemgmt.security.UserPrincipal;
import com.insurance.insurancemgmt.user.User;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class IntegrationStatusQueryControllerTest {

    private static final long CUSTOMER_ID = 42L;

    @Test
    void adminGetsWrappedStatusViewWithTimeline() {
        TestContext ctx = new TestContext();
        UUID correlationId = ctx.stubRequest(CUSTOMER_ID, "CLM-2026-000123");

        var response = ctx.controller.getRequestStatus(correlationId,
                authentication(CUSTOMER_ID, User.Role.ADMIN));
        RequestStatusView view = response.getBody().getData();

        assertThat(response.getBody().getSuccess()).isTrue();
        assertThat(view).isNotNull();
        assertThat(view.correlationId()).isEqualTo(correlationId);
        assertThat(view.partnerCode()).isEqualTo("XBANK");
        assertThat(view.status()).isEqualTo(IntegrationStatus.AWAITING_CALLBACK);
        assertThat(view.partnerReference()).isEqualTo("XB-SURV-7781");
        assertThat(view.timeline()).hasSize(1);
        assertThat(view.timeline().get(0).newStatus()).isEqualTo(IntegrationStatus.RECEIVED);
    }

    @Test
    void agentGetsWrappedStatusView() {
        TestContext ctx = new TestContext();
        UUID correlationId = ctx.stubRequest(CUSTOMER_ID, "CLM-2026-000123");

        var response = ctx.controller.getRequestStatus(correlationId,
                authentication(7L, User.Role.AGENT));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().getData().correlationId()).isEqualTo(correlationId);
    }

    @Test
    void allCustomerWhoOwnsRequestByActorIdCanReadIt() {
        TestContext ctx = new TestContext();
        UUID correlationId = ctx.stubRequest(CUSTOMER_ID, "CLM-2026-000123");

        var response = ctx.controller.getRequestStatus(correlationId,
                authentication(CUSTOMER_ID, User.Role.CUSTOMER));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        verifyNoInteractions(ctx.claimRepository);
    }

    @Test
    void customerWhoOwnsTheClaimCanReadRequestEvenWithoutActorId() {
        TestContext ctx = new TestContext();
        UUID correlationId = ctx.stubRequest(null, "CLM-2026-000123");
        when(ctx.claimRepository.findCustomerUserIdByClaimNumber("CLM-2026-000123"))
                .thenReturn(Optional.of(CUSTOMER_ID));

        var response = ctx.controller.getRequestStatus(correlationId,
                authentication(CUSTOMER_ID, User.Role.CUSTOMER));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void unrelatedCustomerIsForbidden() {
        TestContext ctx = new TestContext();
        UUID correlationId = ctx.stubRequest(999L, "CLM-2026-000123");
        when(ctx.claimRepository.findCustomerUserIdByClaimNumber("CLM-2026-000123"))
                .thenReturn(Optional.of(999L));

        assertThatThrownBy(() -> ctx.controller.getRequestStatus(correlationId,
                authentication(CUSTOMER_ID, User.Role.CUSTOMER)))
                .isInstanceOf(IntegrationException.class)
                .satisfies(ex -> assertThat(((IntegrationException) ex).getCode())
                        .isEqualTo(IntegrationErrorCode.IDENTITY_MISMATCH));
    }

    @Test
    void missingPrincipalIsForbidden() {
        TestContext ctx = new TestContext();
        UUID correlationId = ctx.stubRequest(CUSTOMER_ID, "CLM-2026-000123");

        assertThatThrownBy(() -> ctx.controller.getRequestStatus(correlationId, null))
                .isInstanceOf(IntegrationException.class)
                .satisfies(ex -> assertThat(((IntegrationException) ex).getCode())
                        .isEqualTo(IntegrationErrorCode.IDENTITY_MISMATCH));
    }

    @Test
    void unknownCorrelationIdIsRejected() {
        TestContext ctx = new TestContext();
        UUID id = UUID.randomUUID();
        when(ctx.requestRepository.findByCorrelationId(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> ctx.controller.getRequestStatus(id,
                authentication(CUSTOMER_ID, User.Role.ADMIN)))
                .isInstanceOf(IntegrationException.class)
                .satisfies(ex -> assertThat(((IntegrationException) ex).getCode())
                        .isEqualTo(IntegrationErrorCode.PAYLOAD_INVALID));
    }

    private static Authentication authentication(long id, User.Role role) {
        UserPrincipal principal = new UserPrincipal(id, "user@example.com", "pw", role,
                true, true, true);
        return new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
    }

    private static final class TestContext {
        final IntegrationRequestRepository requestRepository = mock(IntegrationRequestRepository.class);
        final IntegrationStatusHistoryRepository historyRepository =
                mock(IntegrationStatusHistoryRepository.class);
        final ClaimRepository claimRepository = mock(ClaimRepository.class);
        final IntegrationStatusQueryController controller = new IntegrationStatusQueryController(
                requestRepository, historyRepository, claimRepository);

        UUID stubRequest(Long actorId, String claimNumber) {
            UUID correlationId = UUID.randomUUID();
            IntegrationRequest request = mock(IntegrationRequest.class);
            when(request.getCorrelationId()).thenReturn(correlationId);
            when(request.getPartnerCode()).thenReturn("XBANK");
            when(request.getMessageType()).thenReturn("CLAIM.SURVEY.REQUEST");
            when(request.getStatus()).thenReturn(IntegrationStatus.AWAITING_CALLBACK);
            when(request.getPartnerReference()).thenReturn("XB-SURV-7781");
            when(request.getFailureCode()).thenReturn(null);
            when(request.getFailureMessage()).thenReturn(null);
            when(request.getCreatedAt()).thenReturn(Instant.parse("2026-12-30T10:00:00Z"));
            when(request.getUpdatedAt()).thenReturn(Instant.parse("2026-12-30T10:05:00Z"));
            when(request.getCompletedAt()).thenReturn(null);
            when(request.getActorId()).thenReturn(actorId);
            ObjectNode payload = new ObjectMapper().createObjectNode();
            if (claimNumber != null) {
                payload.put("claimNumber", claimNumber);
            }
            when(request.getRequestPayload()).thenReturn(payload);

            IntegrationStatusHistory historyEntry = mock(IntegrationStatusHistory.class);
            when(historyEntry.getChangedAt()).thenReturn(Instant.parse("2026-12-30T10:00:00Z"));
            when(historyEntry.getPreviousStatus()).thenReturn(null);
            when(historyEntry.getNewStatus()).thenReturn(IntegrationStatus.RECEIVED);
            when(historyEntry.getReason()).thenReturn("created");

            when(requestRepository.findByCorrelationId(correlationId))
                    .thenReturn(Optional.of(request));
            when(historyRepository.findByRequest_CorrelationIdOrderByChangedAtAscIdAsc(correlationId))
                    .thenReturn(List.of(historyEntry));
            return correlationId;
        }
    }
}
