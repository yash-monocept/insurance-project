package com.insurance.insurancemgmt.integration.web;

import com.insurance.insurancemgmt.integration.persistence.IntegrationRequest;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatus;
import com.insurance.insurancemgmt.integration.web.IntegrationAdminController.DlqEntry;
import com.insurance.insurancemgmt.integration.web.IntegrationAdminController.RetryResponse;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class IntegrationAdminControllerTest {

    @Test
    void retryDelegatesToRecoveryServiceAndReturnsNewCorrelationId() {
        IntegrationRequestRepository repository = mock(IntegrationRequestRepository.class);
        IntegrationRecoveryService recoveryService = mock(IntegrationRecoveryService.class);
        Authentication authentication = mock(Authentication.class);

        UUID originalId = UUID.randomUUID();
        UUID newId = UUID.randomUUID();
        when(recoveryService.retry(originalId, authentication)).thenReturn(
                new IntegrationRecoveryService.RecoveryOutcome(
                        newId, originalId, "AWAITING_CALLBACK", "XB-SURV-9001", 202));

        IntegrationAdminController controller =
                new IntegrationAdminController(repository, recoveryService);

        var entity = controller.retry(originalId, authentication);

        assertThat(entity.getStatusCode().is2xxSuccessful()).isTrue();
        RetryResponse response = entity.getBody().getData();
        assertThat(response.newCorrelationId()).isEqualTo(newId);
        assertThat(response.originalCorrelationId()).isEqualTo(originalId);
        assertThat(response.status()).isEqualTo("AWAITING_CALLBACK");
        assertThat(response.partnerReference()).isEqualTo("XB-SURV-9001");
        verify(repository, never()).save(any());
    }

    @Test
    void replayDeadLetterDelegatesToRecoveryService() {
        IntegrationRequestRepository repository = mock(IntegrationRequestRepository.class);
        IntegrationRecoveryService recoveryService = mock(IntegrationRecoveryService.class);
        Authentication authentication = mock(Authentication.class);

        UUID originalId = UUID.randomUUID();
        UUID newId = UUID.randomUUID();
        when(recoveryService.retry(originalId, authentication)).thenReturn(
                new IntegrationRecoveryService.RecoveryOutcome(
                        newId, originalId, "AWAITING_CALLBACK", "XB-SURV-9002", 202));

        IntegrationAdminController controller =
                new IntegrationAdminController(repository, recoveryService);

        var entity = controller.replayDeadLetter(originalId, authentication);

        assertThat(entity.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(entity.getBody().getData().newCorrelationId()).isEqualTo(newId);
        verify(recoveryService).retry(originalId, authentication);
    }

    @Test
    void listDeadLetterQueriesAllDeadLetterStatusesAndSortsNewestFirst() {
        IntegrationRequestRepository repository = mock(IntegrationRequestRepository.class);
        IntegrationRecoveryService recoveryService = mock(IntegrationRecoveryService.class);

        IntegrationRequest olderFailed = deadLetterEntry("XBANK", IntegrationStatus.FAILED,
                "PARTNER_UNAVAILABLE", "timeout", Instant.parse("2026-12-30T10:00:00Z"));
        IntegrationRequest newerDeadLettered = deadLetterEntry("XBANK", IntegrationStatus.DEAD_LETTERED,
                null, null, Instant.parse("2026-12-30T11:00:00Z"));
        IntegrationRequest newerTimedOut = deadLetterEntry("XBANK", IntegrationStatus.TIMED_OUT,
                null, null, Instant.parse("2026-12-30T12:00:00Z"));

        List<IntegrationStatus> expectedStatuses = List.of(
                IntegrationStatus.DEAD_LETTERED,
                IntegrationStatus.FAILED,
                IntegrationStatus.TIMED_OUT);
        when(repository.findByStatusIn(expectedStatuses)).thenReturn(
                List.of(olderFailed, newerDeadLettered, newerTimedOut));

        IntegrationAdminController controller =
                new IntegrationAdminController(repository, recoveryService);

        List<DlqEntry> entries = controller.listDeadLetter().getBody().getData();

        assertThat(entries).hasSize(3);
        assertThat(entries.get(0).status()).isEqualTo(IntegrationStatus.TIMED_OUT);
        assertThat(entries.get(1).status()).isEqualTo(IntegrationStatus.DEAD_LETTERED);
        assertThat(entries.get(2).status()).isEqualTo(IntegrationStatus.FAILED);
        assertThat(entries.get(2).failureCode()).isEqualTo("PARTNER_UNAVAILABLE");
        verify(repository).findByStatusIn(expectedStatuses);
    }

    private static IntegrationRequest deadLetterEntry(String partnerCode, IntegrationStatus status,
                                                      String failureCode, String failureMessage,
                                                      Instant updatedAt) {
        IntegrationRequest request = mock(IntegrationRequest.class);
        lenient().when(request.getCorrelationId()).thenReturn(UUID.randomUUID());
        lenient().when(request.getPartnerCode()).thenReturn(partnerCode);
        lenient().when(request.getMessageType()).thenReturn("CLAIM.SURVEY.REQUEST");
        lenient().when(request.getStatus()).thenReturn(status);
        lenient().when(request.getFailureCode()).thenReturn(failureCode);
        lenient().when(request.getFailureMessage()).thenReturn(failureMessage);
        lenient().when(request.getUpdatedAt()).thenReturn(updatedAt);
        lenient().when(request.getCompletedAt()).thenReturn(updatedAt);
        return request;
    }
}
