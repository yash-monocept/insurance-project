package com.insurance.insurancemgmt.integration.persistence;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Integration request lifecycle (ADR-0006).
 *
 * <pre>
 * RECEIVED -> VALIDATED -> SUBMITTED -> AWAITING_CALLBACK -> CALLBACK_RECEIVED
 *          -> APPLIED -> COMPLETED
 * </pre>
 *
 * <p>Non-terminal states may fail to {@code FAILED}; an awaiting or received
 * callback may be dead-lettered, and an awaiting callback may time out.
 * Transitions are validated in one place and applied with compare-and-set
 * updates in {@link IntegrationRequestService}.</p>
 */
public enum IntegrationStatus {

    RECEIVED,
    VALIDATED,
    SUBMITTED,
    AWAITING_CALLBACK,
    CALLBACK_RECEIVED,
    APPLIED,
    COMPLETED,
    FAILED,
    TIMED_OUT,
    DEAD_LETTERED;

    private static final Map<IntegrationStatus, Set<IntegrationStatus>> ALLOWED;

    static {
        Map<IntegrationStatus, Set<IntegrationStatus>> transitions = new EnumMap<>(IntegrationStatus.class);
        transitions.put(RECEIVED, EnumSet.of(VALIDATED, FAILED));
        transitions.put(VALIDATED, EnumSet.of(SUBMITTED, FAILED));
        transitions.put(SUBMITTED, EnumSet.of(AWAITING_CALLBACK, FAILED));
        transitions.put(AWAITING_CALLBACK,
                EnumSet.of(CALLBACK_RECEIVED, FAILED, TIMED_OUT, DEAD_LETTERED));
        transitions.put(CALLBACK_RECEIVED, EnumSet.of(APPLIED, FAILED, DEAD_LETTERED));
        transitions.put(APPLIED, EnumSet.of(COMPLETED));
        transitions.put(COMPLETED, EnumSet.noneOf(IntegrationStatus.class));
        transitions.put(FAILED, EnumSet.noneOf(IntegrationStatus.class));
        transitions.put(TIMED_OUT, EnumSet.noneOf(IntegrationStatus.class));
        transitions.put(DEAD_LETTERED, EnumSet.noneOf(IntegrationStatus.class));
        ALLOWED = Collections.unmodifiableMap(transitions);
    }

    public Set<IntegrationStatus> allowedTransitions() {
        return Collections.unmodifiableSet(ALLOWED.get(this));
    }

    public boolean canTransitionTo(IntegrationStatus target) {
        return target != null && ALLOWED.get(this).contains(target);
    }

    public boolean isTerminal() {
        return ALLOWED.get(this).isEmpty();
    }

    /**
     * Validates a transition against the state machine, throwing
     * {@link IllegalIntegrationTransitionException} when it is not allowed.
     */
    public static void requireTransition(IntegrationStatus from, IntegrationStatus to) {
        if (from == null || to == null || !from.canTransitionTo(to)) {
            throw new IllegalIntegrationTransitionException(from, to);
        }
    }
}
