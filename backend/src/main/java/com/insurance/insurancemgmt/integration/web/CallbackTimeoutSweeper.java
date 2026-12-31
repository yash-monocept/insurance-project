package com.insurance.insurancemgmt.integration.web;

import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.metrics.IntegrationMetrics;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequest;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestService;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatus;
import com.insurance.insurancemgmt.integration.persistence.IntegrationTransitionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Scheduled sweeper (M9, ADR-0006) that transitions integration requests stuck in
 * {@link IntegrationStatus#AWAITING_CALLBACK} beyond their partner's configured
 * callback timeout to {@link IntegrationStatus#TIMED_OUT}.
 *
 * <p>Registered as a bean by {@code IntegrationLifecycleConfig} only when
 * {@code app.integration.enabled=true}. Uses a fixed delay so consecutive runs
 * never overlap. Every {@code AWAITING_CALLBACK} request is considered against
 * the callback timeout of the partner that owns it.</p>
 */
public class CallbackTimeoutSweeper {

    private static final Logger log = LoggerFactory.getLogger(CallbackTimeoutSweeper.class);
    static final long DEFAULT_CALLBACK_TIMEOUT_SECONDS = 1800L;

    private final IntegrationRequestRepository requestRepository;
    private final IntegrationRequestService requestService;
    private final Clock clock;
    private final Function<String, Long> callbackTimeoutSecondsResolver;
    private final IntegrationMetrics metrics;

    /**
     * Convenience constructor with a single timeout for every partner.
     */
    public CallbackTimeoutSweeper(IntegrationRequestRepository requestRepository,
                                  IntegrationRequestService requestService,
                                  Clock clock,
                                  long callbackTimeoutSeconds) {
        this(requestRepository, requestService, clock,
                partnerCode -> callbackTimeoutSeconds, new IntegrationMetrics(null));
    }

    public CallbackTimeoutSweeper(IntegrationRequestRepository requestRepository,
                                  IntegrationRequestService requestService,
                                  Clock clock,
                                  long callbackTimeoutSeconds,
                                  IntegrationMetrics metrics) {
        this(requestRepository, requestService, clock,
                partnerCode -> callbackTimeoutSeconds, metrics);
    }

    /**
     * @param callbackTimeoutSecondsResolver resolves the callback timeout in
     *                                       seconds for a partner code; must
     *                                       return a positive value (the
     *                                       default is used otherwise)
     */
    public CallbackTimeoutSweeper(IntegrationRequestRepository requestRepository,
                                  IntegrationRequestService requestService,
                                  Clock clock,
                                  Function<String, Long> callbackTimeoutSecondsResolver) {
        this(requestRepository, requestService, clock,
                callbackTimeoutSecondsResolver, new IntegrationMetrics(null));
    }

    public CallbackTimeoutSweeper(IntegrationRequestRepository requestRepository,
                                  IntegrationRequestService requestService,
                                  Clock clock,
                                  Function<String, Long> callbackTimeoutSecondsResolver,
                                  IntegrationMetrics metrics) {
        this.requestRepository = Objects.requireNonNull(requestRepository, "requestRepository");
        this.requestService = Objects.requireNonNull(requestService, "requestService");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.callbackTimeoutSecondsResolver = Objects.requireNonNull(
                callbackTimeoutSecondsResolver, "callbackTimeoutSecondsResolver");
        this.metrics = metrics == null ? new IntegrationMetrics(null) : metrics;
    }

    /**
     * Runs every 5 minutes by default (first run 60 seconds after startup).
     * Transitions each {@code AWAITING_CALLBACK} request whose {@code updatedAt}
     * is older than its partner's callback timeout to {@code TIMED_OUT}.
     */
    @Scheduled(
            fixedDelayString = "${app.integration.sweeper.fixed-delay-ms:300000}",
            initialDelayString = "${app.integration.sweeper.initial-delay-ms:60000}")
    public void sweepTimeouts() {
        Instant now = clock.instant();
        List<IntegrationRequest> awaiting =
                requestRepository.findByStatus(IntegrationStatus.AWAITING_CALLBACK);
        if (awaiting.isEmpty()) {
            return;
        }

        for (IntegrationRequest request : awaiting) {
            long timeoutSeconds = timeoutSecondsFor(request.getPartnerCode());
            Instant updatedAt = request.getUpdatedAt();
            if (updatedAt == null) {
                continue;
            }
            Instant timeoutAt = updatedAt.plusSeconds(timeoutSeconds);
            if (timeoutAt.isAfter(now)) {
                continue;
            }
            try {
                IntegrationTransitionResult result = requestService.transition(
                        request.getCorrelationId(),
                        IntegrationStatus.AWAITING_CALLBACK,
                        IntegrationStatus.TIMED_OUT,
                        "Callback timeout after " + timeoutSeconds + " seconds");
                if (result.applied()) {
                    metrics.recordTimeout(request.getPartnerCode());
                    log.info("event=integration_timeout correlationId={} partnerCode={} timeoutSeconds={}",
                            request.getCorrelationId(), request.getPartnerCode(), timeoutSeconds);
                }
            } catch (Exception ex) {
                // Log and continue; a concurrent update or terminal state is not fatal.
                metrics.recordError("timeout", request.getPartnerCode(),
                        IntegrationErrorCode.INTERNAL_ERROR.name());
                log.warn("event=integration_timeout_failed correlationId={} partnerCode={} error={}",
                        request.getCorrelationId(), request.getPartnerCode(), ex.getMessage());
            }
        }
    }

    private long timeoutSecondsFor(String partnerCode) {
        Long resolved;
        try {
            resolved = callbackTimeoutSecondsResolver.apply(partnerCode);
        } catch (Exception ex) {
            resolved = null;
        }
        if (resolved == null || resolved <= 0) {
            return DEFAULT_CALLBACK_TIMEOUT_SECONDS;
        }
        return resolved;
    }
}
