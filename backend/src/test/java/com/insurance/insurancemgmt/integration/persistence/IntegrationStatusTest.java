package com.insurance.insurancemgmt.integration.persistence;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IntegrationStatusTest {

    @Test
    void definesTheDocumentedHappyPathAndFailureTransitions() {
        Map<IntegrationStatus, Set<IntegrationStatus>> expected = Map.ofEntries(
                Map.entry(IntegrationStatus.RECEIVED,
                        EnumSet.of(IntegrationStatus.VALIDATED, IntegrationStatus.FAILED)),
                Map.entry(IntegrationStatus.VALIDATED,
                        EnumSet.of(IntegrationStatus.SUBMITTED, IntegrationStatus.FAILED)),
                Map.entry(IntegrationStatus.SUBMITTED,
                        EnumSet.of(IntegrationStatus.AWAITING_CALLBACK, IntegrationStatus.FAILED)),
                Map.entry(IntegrationStatus.AWAITING_CALLBACK,
                        EnumSet.of(IntegrationStatus.CALLBACK_RECEIVED, IntegrationStatus.FAILED,
                                IntegrationStatus.TIMED_OUT, IntegrationStatus.DEAD_LETTERED)),
                Map.entry(IntegrationStatus.CALLBACK_RECEIVED,
                        EnumSet.of(IntegrationStatus.APPLIED, IntegrationStatus.FAILED,
                                IntegrationStatus.DEAD_LETTERED)),
                Map.entry(IntegrationStatus.APPLIED,
                        EnumSet.of(IntegrationStatus.COMPLETED)),
                Map.entry(IntegrationStatus.COMPLETED, EnumSet.noneOf(IntegrationStatus.class)),
                Map.entry(IntegrationStatus.FAILED, EnumSet.noneOf(IntegrationStatus.class)),
                Map.entry(IntegrationStatus.TIMED_OUT, EnumSet.noneOf(IntegrationStatus.class)),
                Map.entry(IntegrationStatus.DEAD_LETTERED, EnumSet.noneOf(IntegrationStatus.class)));

        for (IntegrationStatus status : IntegrationStatus.values()) {
            assertThat(status.allowedTransitions())
                    .as("allowed transitions from %s", status)
                    .containsExactlyInAnyOrderElementsOf(expected.get(status));
        }
    }

    @Test
    void canTransitionToChecksMembershipAndNull() {
        assertThat(IntegrationStatus.RECEIVED.canTransitionTo(IntegrationStatus.VALIDATED)).isTrue();
        assertThat(IntegrationStatus.RECEIVED.canTransitionTo(IntegrationStatus.COMPLETED)).isFalse();
        assertThat(IntegrationStatus.RECEIVED.canTransitionTo(null)).isFalse();
        assertThat(IntegrationStatus.COMPLETED.canTransitionTo(IntegrationStatus.FAILED)).isFalse();
        assertThat(IntegrationStatus.FAILED.canTransitionTo(IntegrationStatus.RECEIVED)).isFalse();
    }

    @Test
    void identifiesTerminalStates() {
        assertThat(EnumSet.allOf(IntegrationStatus.class).stream()
                .filter(IntegrationStatus::isTerminal))
                .containsExactlyInAnyOrder(
                        IntegrationStatus.COMPLETED,
                        IntegrationStatus.FAILED,
                        IntegrationStatus.TIMED_OUT,
                        IntegrationStatus.DEAD_LETTERED);
    }

    @Test
    void allowedTransitionSetCannotBeMutatedByCallers() {
        assertThatThrownBy(() -> IntegrationStatus.RECEIVED.allowedTransitions()
                .add(IntegrationStatus.COMPLETED))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void requireTransitionAcceptsAllowedAndRejectsIllegalOrNullTransitions() {
        assertThatCode(() -> IntegrationStatus.requireTransition(
                IntegrationStatus.RECEIVED, IntegrationStatus.VALIDATED))
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> IntegrationStatus.requireTransition(
                IntegrationStatus.RECEIVED, IntegrationStatus.COMPLETED))
                .isInstanceOfSatisfying(IllegalIntegrationTransitionException.class, ex -> {
                    assertThat(ex.getFrom()).isEqualTo(IntegrationStatus.RECEIVED);
                    assertThat(ex.getTo()).isEqualTo(IntegrationStatus.COMPLETED);
                    assertThat(ex.getMessage()).contains("RECEIVED", "COMPLETED");
                });
        assertThatThrownBy(() -> IntegrationStatus.requireTransition(
                IntegrationStatus.COMPLETED, IntegrationStatus.FAILED))
                .isInstanceOf(IllegalIntegrationTransitionException.class);
        assertThatThrownBy(() -> IntegrationStatus.requireTransition(
                null, IntegrationStatus.RECEIVED))
                .isInstanceOf(IllegalIntegrationTransitionException.class);
        assertThatThrownBy(() -> IntegrationStatus.requireTransition(
                IntegrationStatus.RECEIVED, null))
                .isInstanceOf(IllegalIntegrationTransitionException.class);
        assertThatThrownBy(() -> IntegrationStatus.requireTransition(null, null))
                .isInstanceOf(IllegalIntegrationTransitionException.class);
    }
}
