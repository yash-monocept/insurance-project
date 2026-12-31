package com.insurance.insurancemgmt.integration.envelope;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

/**
 * Payload for {@code CLAIM.SURVEY.REQUEST} v1.0 (reference profile).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ClaimSurveyRequestPayload(
        @NotNull @Pattern(regexp = "^CLM-[A-Za-z0-9-]{1,40}$") String claimNumber,
        @NotNull @Pattern(regexp = "^POL-[A-Za-z0-9-]{1,40}$") String policyNumber,
        @NotNull LocalDate incidentDate,
        @NotNull SurveyType surveyType,
        @NotNull @Valid Vehicle vehicle,
        @Valid IncidentLocation incidentLocation,
        @NotNull @Valid Money claimAmount,
        @Valid Contact contact) implements IntegrationPayload {

    public enum SurveyType {
        MOTOR_DAMAGE_ASSESSMENT,
        MOTOR_THEFT_INVESTIGATION
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Vehicle(
            @NotNull @Pattern(regexp = "^[A-Z0-9-]{4,20}$") String registrationNumber,
            @NotNull @Size(min = 1, max = 60) String make,
            @NotNull @Size(min = 1, max = 60) String model,
            @Min(1900) @Max(2100) Integer manufactureYear) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record IncidentLocation(
            @NotNull @Size(min = 1, max = 80) String city,
            @Size(min = 2, max = 80) String state) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Contact(
            @Size(min = 1, max = 120) String name,
            @Pattern(regexp = "^\\+?[0-9]{7,15}$") String mobile,
            @Size(max = 254)
            @Pattern(regexp = "^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$") String email) {
    }
}
