package com.insurance.insurancemgmt.integration.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequest;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestService;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatus;
import com.insurance.insurancemgmt.integration.web.dto.SubmitClaimSurveyResponse;
import com.insurance.insurancemgmt.security.UserPrincipal;
import com.insurance.insurancemgmt.user.User;
import com.insurance.insurancemgmt.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class IntegrationRecoveryServiceTest {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-30T10:00:00Z"), ZoneOffset.UTC);
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void retryRebuildsValidEnvelopeAndResubmitsWithOriginalActor() throws Exception {
        IntegrationRequestRepository repository = mock(IntegrationRequestRepository.class);
        IntegrationRequestService requestService = mock(IntegrationRequestService.class);
        SubmitClaimSurveyService submitService = mock(SubmitClaimSurveyService.class);
        UserRepository userRepository = mock(UserRepository.class);

        UUID originalId = UUID.randomUUID();
        UUID newId = UUID.randomUUID();
        IntegrationRequest original = failedRequest(originalId,
                42L, "CUSTOMER", "CUSTOMER_PORTAL");
        when(requestService.findByCorrelationId(originalId)).thenReturn(Optional.of(original));

        User actor = mock(User.class);
        when(actor.getId()).thenReturn(42L);
        when(actor.getEmail()).thenReturn("customer@example.com");
        when(actor.getPassword()).thenReturn("hash");
        when(actor.getRole()).thenReturn(User.Role.CUSTOMER);
        when(actor.getActive()).thenReturn(true);
        when(actor.getEmailVerified()).thenReturn(true);
        when(actor.getPhoneVerified()).thenReturn(true);
        when(userRepository.findById(42L)).thenReturn(Optional.of(actor));

        when(submitService.submit(any(byte[].class), any(Authentication.class)))
                .thenAnswer(invocation -> {
                    byte[] raw = invocation.getArgument(0);
                    JsonNode envelope = objectMapper.readTree(raw);
                    assertNewEnvelope(envelope, originalId);
                    return new SubmitClaimSurveyService.SubmitOutcome(
                            new SubmitClaimSurveyResponse(newId.toString(), "AWAITING_CALLBACK",
                                    "XB-SURV-9999"), 202);
                });

        IntegrationRecoveryService service = new IntegrationRecoveryService(
                repository, requestService, submitService, userRepository, objectMapper, CLOCK);

        var outcome = service.retry(originalId,
                adminAuthentication(1L));

        assertThat(outcome.newCorrelationId()).isEqualTo(newId);
        assertThat(outcome.originalCorrelationId()).isEqualTo(originalId);
        assertThat(outcome.status()).isEqualTo("AWAITING_CALLBACK");
        assertThat(outcome.partnerReference()).isEqualTo("XB-SURV-9999");
        assertThat(outcome.httpStatus()).isEqualTo(202);

        ArgumentCaptor<Authentication> authCaptor = ArgumentCaptor.forClass(Authentication.class);
        verify(submitService).submit(any(byte[].class), authCaptor.capture());
        UserPrincipal principal = (UserPrincipal) authCaptor.getValue().getPrincipal();
        assertThat(principal.getId()).isEqualTo(42L);
        assertThat(principal.getRole()).isEqualTo(User.Role.CUSTOMER);
    }

    @Test
    void retryFallsBackToCurrentAdminWhenOriginalActorNoLongerExists() throws Exception {
        IntegrationRequestRepository repository = mock(IntegrationRequestRepository.class);
        IntegrationRequestService requestService = mock(IntegrationRequestService.class);
        SubmitClaimSurveyService submitService = mock(SubmitClaimSurveyService.class);
        UserRepository userRepository = mock(UserRepository.class);

        UUID originalId = UUID.randomUUID();
        UUID newId = UUID.randomUUID();
        IntegrationRequest original = failedRequest(originalId, 99L, "CUSTOMER", "CUSTOMER_PORTAL");
        when(requestService.findByCorrelationId(originalId)).thenReturn(Optional.of(original));
        when(userRepository.findById(99L)).thenReturn(Optional.empty());
        when(submitService.submit(any(byte[].class), any(Authentication.class)))
                .thenAnswer(invocation -> {
                    JsonNode envelope = objectMapper.readTree(invocation.<byte[]>getArgument(0));
                    assertThat(envelope.path("request").path("metadata").path("actor")
                            .path("id").asText()).isEqualTo("1");
                    assertThat(envelope.path("request").path("metadata").path("actor")
                            .path("role").asText()).isEqualTo("ADMIN");
                    return new SubmitClaimSurveyService.SubmitOutcome(
                            new SubmitClaimSurveyResponse(newId.toString(), "AWAITING_CALLBACK",
                                    "XB-SURV-8888"), 202);
                });

        IntegrationRecoveryService service = new IntegrationRecoveryService(
                repository, requestService, submitService, userRepository, objectMapper, CLOCK);

        var outcome = service.retry(originalId, adminAuthentication(1L));

        assertThat(outcome.newCorrelationId()).isEqualTo(newId);
        verify(submitService).submit(any(byte[].class), any(Authentication.class));
    }

    @Test
    void retryRejectsSuccessfulAndUnknownStatuses() {
        IntegrationRequestRepository repository = mock(IntegrationRequestRepository.class);
        IntegrationRequestService requestService = mock(IntegrationRequestService.class);
        SubmitClaimSurveyService submitService = mock(SubmitClaimSurveyService.class);
        UserRepository userRepository = mock(UserRepository.class);

        UUID completedId = UUID.randomUUID();
        IntegrationRequest completed = mock(IntegrationRequest.class);
        when(completed.getStatus()).thenReturn(IntegrationStatus.COMPLETED);
        when(completed.getCorrelationId()).thenReturn(completedId);
        when(requestService.findByCorrelationId(completedId)).thenReturn(Optional.of(completed));
        IntegrationRecoveryService service = new IntegrationRecoveryService(
                repository, requestService, submitService, userRepository, objectMapper, CLOCK);

        assertThatThrownBy(() -> service.retry(completedId, adminAuthentication(1L)))
                .isInstanceOf(IntegrationException.class)
                .satisfies(ex -> assertThat(((IntegrationException) ex).getCode())
                        .isEqualTo(IntegrationErrorCode.PAYLOAD_INVALID));

        UUID missingId = UUID.randomUUID();
        when(requestService.findByCorrelationId(missingId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.retry(missingId, adminAuthentication(1L)))
                .isInstanceOf(IntegrationException.class)
                .satisfies(ex -> assertThat(((IntegrationException) ex).getCode())
                        .isEqualTo(IntegrationErrorCode.PAYLOAD_INVALID));
        verifyNoInteractions(submitService);
    }

    private void assertNewEnvelope(JsonNode envelope, UUID originalId) {
        JsonNode header = envelope.path("header");
        assertThat(header.path("messageType").asText()).isEqualTo("CLAIM.SURVEY.REQUEST");
        assertThat(header.path("source").asText()).isEqualTo("INSURANCE_MS");
        assertThat(header.path("target").asText()).isEqualTo("XBANK");
        assertThat(header.path("timestamp").asText()).isEqualTo("2026-12-30T10:00:00Z");
        assertThat(header.path("idempotencyKey").asText())
                .startsWith("retry-")
                .hasSizeLessThanOrEqualTo(128);
        assertThat(header.path("correlationId").asText()).isNotEqualTo(originalId.toString());
        assertThat(header.path("messageId").asText()).isNotBlank();

        JsonNode metadata = envelope.path("request").path("metadata");
        assertThat(metadata.path("source").asText()).isEqualTo("CUSTOMER_PORTAL");
        assertThat(metadata.path("company").asText()).isEqualTo("XBANK");
        assertThat(metadata.path("actor").path("type").asText()).isEqualTo("USER");
        assertThat(metadata.path("actor").path("id").asText()).isEqualTo("42");
        assertThat(metadata.path("actor").path("role").asText()).isEqualTo("CUSTOMER");
        assertThat(envelope.path("request").path("payload").path("claimNumber").asText())
                .isEqualTo("CLM-2026-000123");
    }

    private IntegrationRequest failedRequest(UUID correlationId, Long actorId,
                                             String actorRole, String metadataSource) {
        IntegrationRequest request = mock(IntegrationRequest.class);
        lenient().when(request.getCorrelationId()).thenReturn(correlationId);
        lenient().when(request.getPartnerCode()).thenReturn("XBANK");
        lenient().when(request.getMessageType()).thenReturn("CLAIM.SURVEY.REQUEST");
        lenient().when(request.getSchemaVersion()).thenReturn("1.0");
        lenient().when(request.getStatus()).thenReturn(IntegrationStatus.TIMED_OUT);
        lenient().when(request.getActorId()).thenReturn(actorId);
        lenient().when(request.getActorRole()).thenReturn(actorRole);
        lenient().when(request.getMetadataSource()).thenReturn(metadataSource);
        ObjectNode payload = objectMapper.createObjectNode()
                .put("claimNumber", "CLM-2026-000123")
                .put("policyNumber", "POL-2026-0001");
        lenient().when(request.getRequestPayload()).thenReturn(payload);
        return request;
    }

    private static Authentication adminAuthentication(long id) {
        UserPrincipal principal = new UserPrincipal(id, "admin@insurance.com", "pw",
                User.Role.ADMIN, true, true, true);
        return new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
    }
}
