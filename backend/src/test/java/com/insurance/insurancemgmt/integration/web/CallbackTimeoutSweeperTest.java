package com.insurance.insurancemgmt.integration.web;

import com.insurance.insurancemgmt.integration.persistence.IntegrationRequest;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestService;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatus;
import com.insurance.insurancemgmt.integration.persistence.IntegrationTransitionResult;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class CallbackTimeoutSweeperTest {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-30T10:00:00Z"), ZoneOffset.UTC);

    @Test
    void doesNothingWhenNoAwaitingRequests() {
        IntegrationRequestRepository repository = mock(IntegrationRequestRepository.class);
        IntegrationRequestService service = mock(IntegrationRequestService.class);
        when(repository.findByStatus(IntegrationStatus.AWAITING_CALLBACK)).thenReturn(List.of());

        CallbackTimeoutSweeper sweeper = new CallbackTimeoutSweeper(
                repository, service, CLOCK, 1800);

        sweeper.sweepTimeouts();

        verifyNoInteractions(service);
    }

    @Test
    void transitionsStaleAwaitingRequestToTimedOut() {
        IntegrationRequestRepository repository = mock(IntegrationRequestRepository.class);
        IntegrationRequestService service = mock(IntegrationRequestService.class);
        UUID correlationId = UUID.randomUUID();
        IntegrationRequest stale = awaiting(correlationId, "XBANK",
                Instant.parse("2026-12-30T09:29:59Z"));
        when(repository.findByStatus(IntegrationStatus.AWAITING_CALLBACK)).thenReturn(List.of(stale));
        when(service.transition(correlationId, IntegrationStatus.AWAITING_CALLBACK,
                IntegrationStatus.TIMED_OUT, "Callback timeout after 1800 seconds"))
                .thenReturn(new IntegrationTransitionResult(true, stale));

        CallbackTimeoutSweeper sweeper = new CallbackTimeoutSweeper(
                repository, service, CLOCK, 1800);

        sweeper.sweepTimeouts();

        verify(service).transition(correlationId, IntegrationStatus.AWAITING_CALLBACK,
                IntegrationStatus.TIMED_OUT, "Callback timeout after 1800 seconds");
    }

    @Test
    void doesNotTransitionRequestsStillInsideTheirTimeout() {
        IntegrationRequestRepository repository = mock(IntegrationRequestRepository.class);
        IntegrationRequestService service = mock(IntegrationRequestService.class);
        IntegrationRequest fresh = awaiting(UUID.randomUUID(), "XBANK",
                Instant.parse("2026-12-30T09:30:01Z"));
        when(repository.findByStatus(IntegrationStatus.AWAITING_CALLBACK)).thenReturn(List.of(fresh));

        CallbackTimeoutSweeper sweeper = new CallbackTimeoutSweeper(
                repository, service, CLOCK, 1800);

        sweeper.sweepTimeouts();

        verifyNoInteractions(service);
    }

    @Test
    void appliesEachPartnersOwnCallbackTimeout() {
        IntegrationRequestRepository repository = mock(IntegrationRequestRepository.class);
        IntegrationRequestService service = mock(IntegrationRequestService.class);
        UUID slowPartnerId = UUID.randomUUID();
        UUID fastPartnerId = UUID.randomUUID();
        Instant updatedAt = Instant.parse("2026-12-30T09:45:00Z"); // 15 minutes ago
        IntegrationRequest slow = awaiting(slowPartnerId, "SLOW", updatedAt);
        IntegrationRequest fast = awaiting(fastPartnerId, "FAST", updatedAt);
        when(repository.findByStatus(IntegrationStatus.AWAITING_CALLBACK))
                .thenReturn(List.of(slow, fast));
        when(service.transition(any(), any(), any(), anyString()))
                .thenAnswer(invocation -> new IntegrationTransitionResult(true, fast));

        CallbackTimeoutSweeper sweeper = new CallbackTimeoutSweeper(
                repository, service, CLOCK,
                partnerCode -> "FAST".equals(partnerCode) ? 600L : 1800L);

        sweeper.sweepTimeouts();

        verify(service).transition(eq(fastPartnerId), eq(IntegrationStatus.AWAITING_CALLBACK),
                eq(IntegrationStatus.TIMED_OUT), eq("Callback timeout after 600 seconds"));
        verify(service, never()).transition(eq(slowPartnerId), any(), any(), anyString());
        verify(service, times(1)).transition(any(), any(), any(), anyString());
    }

    @Test
    void continuesWhenOneTransitionFails() {
        IntegrationRequestRepository repository = mock(IntegrationRequestRepository.class);
        IntegrationRequestService service = mock(IntegrationRequestService.class);
        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();
        IntegrationRequest first = awaiting(firstId, "XBANK", Instant.parse("2026-12-30T09:00:00Z"));
        IntegrationRequest second = awaiting(secondId, "XBANK", Instant.parse("2026-12-30T09:05:00Z"));
        when(repository.findByStatus(IntegrationStatus.AWAITING_CALLBACK))
                .thenReturn(List.of(first, second));
        when(service.transition(eq(firstId), any(), any(), anyString()))
                .thenThrow(new IllegalStateException("concurrent update"));
        when(service.transition(eq(secondId), any(), any(), anyString()))
                .thenReturn(new IntegrationTransitionResult(true, second));

        CallbackTimeoutSweeper sweeper = new CallbackTimeoutSweeper(
                repository, service, CLOCK, 1800);

        sweeper.sweepTimeouts();

        verify(service).transition(eq(secondId), eq(IntegrationStatus.AWAITING_CALLBACK),
                eq(IntegrationStatus.TIMED_OUT), anyString());
    }

    @Test
    void fallsBackToDefaultTimeoutWhenResolverReturnsInvalidValue() {
        IntegrationRequestRepository repository = mock(IntegrationRequestRepository.class);
        IntegrationRequestService service = mock(IntegrationRequestService.class);
        UUID id = UUID.randomUUID();
        IntegrationRequest stale = awaiting(id, "XBANK", Instant.parse("2026-12-30T09:00:00Z"));
        when(repository.findByStatus(IntegrationStatus.AWAITING_CALLBACK)).thenReturn(List.of(stale));
        when(service.transition(eq(id), any(), any(), anyString()))
                .thenReturn(new IntegrationTransitionResult(true, stale));

        CallbackTimeoutSweeper sweeper = new CallbackTimeoutSweeper(
                repository, service, CLOCK, partnerCode -> 0L);

        sweeper.sweepTimeouts();

        verify(service).transition(id, IntegrationStatus.AWAITING_CALLBACK,
                IntegrationStatus.TIMED_OUT, "Callback timeout after 1800 seconds");
        assertThat(CallbackTimeoutSweeper.DEFAULT_CALLBACK_TIMEOUT_SECONDS).isEqualTo(1800L);
    }

    private static IntegrationRequest awaiting(UUID correlationId, String partnerCode,
                                               Instant updatedAt) {
        IntegrationRequest request = mock(IntegrationRequest.class);
        lenient().when(request.getCorrelationId()).thenReturn(correlationId);
        lenient().when(request.getPartnerCode()).thenReturn(partnerCode);
        lenient().when(request.getUpdatedAt()).thenReturn(updatedAt);
        return request;
    }
}
