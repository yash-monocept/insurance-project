package com.insurance.insurancemgmt.integration.client.xbank;

import com.insurance.insurancemgmt.integration.client.PartnerSubmitResult;
import com.insurance.insurancemgmt.integration.client.SurveyResultOutcome;
import com.insurance.insurancemgmt.integration.client.xbank.dto.XBankSubmitResponse;
import com.insurance.insurancemgmt.integration.envelope.ClaimSurveyResultPayload;
import com.insurance.insurancemgmt.integration.envelope.Money;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class XBankMapperTest {

    private final XBankMapper mapper = new XBankMapper();

    @Test
    void mapsPartnerSubmitResponseToInternalResult() {
        PartnerSubmitResult result = mapper.toSubmitResult(
                new XBankSubmitResponse("XB-SURV-7781"));
        assertThat(result.partnerReference()).isEqualTo("XB-SURV-7781");
    }

    @Test
    void rejectsMissingBlankOrOverlongPartnerReference() {
        assertThatThrownBy(() -> mapper.toSubmitResult(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> mapper.toSubmitResult(new XBankSubmitResponse(null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> mapper.toSubmitResult(new XBankSubmitResponse("  ")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> mapper.toSubmitResult(new XBankSubmitResponse("X".repeat(101))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void mapsCompletedAndFailedResultPayloadsToInternalOutcomes() {
        ClaimSurveyResultPayload completed = new ClaimSurveyResultPayload(
                "CLM-2026-000123", "XB-SURV-7781",
                ClaimSurveyResultPayload.SurveyStatus.COMPLETED,
                java.time.Instant.parse("2026-12-30T10:55:00Z"),
                new ClaimSurveyResultPayload.Surveyor("R. Menon", "SURV-KA-2211"),
                new ClaimSurveyResultPayload.Assessment(true, false,
                        new Money("62000.00", "INR"),
                        ClaimSurveyResultPayload.Recommendation.PARTIAL),
                "remarks", null);
        SurveyResultOutcome completedOutcome = mapper.toSurveyResultOutcome(completed);
        assertThat(completedOutcome.claimNumber()).isEqualTo("CLM-2026-000123");
        assertThat(completedOutcome.partnerReference()).isEqualTo("XB-SURV-7781");
        assertThat(completedOutcome.status()).isEqualTo(SurveyResultOutcome.Status.COMPLETED);
        assertThat(completedOutcome.failureReason()).isNull();

        ClaimSurveyResultPayload failed = new ClaimSurveyResultPayload(
                "CLM-2026-000124", "XB-SURV-7782",
                ClaimSurveyResultPayload.SurveyStatus.FAILED,
                null, null, null, null,
                "Vehicle could not be located for inspection.");
        SurveyResultOutcome failedOutcome = mapper.toSurveyResultOutcome(failed);
        assertThat(failedOutcome.status()).isEqualTo(SurveyResultOutcome.Status.FAILED);
        assertThat(failedOutcome.failureReason())
                .isEqualTo("Vehicle could not be located for inspection.");
    }
}
