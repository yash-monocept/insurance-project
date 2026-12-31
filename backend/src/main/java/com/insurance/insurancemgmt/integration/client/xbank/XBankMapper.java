package com.insurance.insurancemgmt.integration.client.xbank;

import com.insurance.insurancemgmt.integration.client.PartnerSubmitResult;
import com.insurance.insurancemgmt.integration.client.SurveyResultOutcome;
import com.insurance.insurancemgmt.integration.client.xbank.dto.XBankSubmitResponse;
import com.insurance.insurancemgmt.integration.envelope.ClaimSurveyResultPayload;

/**
 * Anti-corruption layer mapper between X Bank DTOs/wire payloads and internal
 * integration types (M5). Partner shape changes stop here.
 */
public class XBankMapper {

    public PartnerSubmitResult toSubmitResult(XBankSubmitResponse response) {
        if (response == null || response.partnerReference() == null
                || response.partnerReference().isBlank()) {
            throw new IllegalArgumentException("X Bank submit response is missing partnerReference");
        }
        if (response.partnerReference().length() > 100) {
            throw new IllegalArgumentException("X Bank partnerReference exceeds contract limit");
        }
        return new PartnerSubmitResult(response.partnerReference());
    }

    public SurveyResultOutcome toSurveyResultOutcome(ClaimSurveyResultPayload payload) {
        if (payload == null) {
            throw new IllegalArgumentException("result payload is required");
        }
        SurveyResultOutcome.Status status = payload.surveyStatus()
                == ClaimSurveyResultPayload.SurveyStatus.COMPLETED
                ? SurveyResultOutcome.Status.COMPLETED
                : SurveyResultOutcome.Status.FAILED;
        return new SurveyResultOutcome(payload.claimNumber(), payload.partnerReference(),
                status, payload.failureReason());
    }
}
