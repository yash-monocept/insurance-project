package com.insurance.insurancemgmt.integration.envelope;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;

/**
 * Payload for {@code CLAIM.SURVEY.RESULT} v1.0 (reference profile).
 *
 * <p>{@code COMPLETED} requires surveyedAt, surveyor and assessment;
 * {@code FAILED} requires failureReason and forbids assessment.</p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ClaimSurveyResultPayload(
        @NotNull @Pattern(regexp = "^CLM-[A-Za-z0-9-]{1,40}$") String claimNumber,
        @NotNull @Size(min = 1, max = 64) String partnerReference,
        @NotNull SurveyStatus surveyStatus,
        Instant surveyedAt,
        @Valid Surveyor surveyor,
        @Valid Assessment assessment,
        @Size(max = 1000) String remarks,
        @Size(min = 1, max = 500) String failureReason) implements IntegrationPayload {

    public enum SurveyStatus {
        COMPLETED,
        FAILED
    }

    public enum Recommendation {
        APPROVE,
        PARTIAL,
        REJECT,
        REFER
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Surveyor(
            @NotNull @Size(min = 1, max = 120) String name,
            @NotNull @Size(min = 1, max = 60) String registrationNumber) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Assessment(
            boolean repairable,
            boolean totalLoss,
            @NotNull @Valid Money estimatedRepairCost,
            @NotNull Recommendation recommendation) {
    }

    @JsonIgnore
    @AssertTrue(message = "surveyedAt, surveyor and assessment are required when surveyStatus is COMPLETED")
    public boolean isCompletedPayloadValid() {
        return surveyStatus != SurveyStatus.COMPLETED
                || (surveyedAt != null && surveyor != null && assessment != null);
    }

    @JsonIgnore
    @AssertTrue(message = "failureReason is required and assessment is forbidden when surveyStatus is FAILED")
    public boolean isFailedPayloadValid() {
        return surveyStatus != SurveyStatus.FAILED
                || (failureReason != null && !failureReason.isEmpty() && assessment == null);
    }
}
