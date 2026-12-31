package com.insurance.insurancemgmt.integration.envelope;

/**
 * Marker for message-type specific payload records. New message types add an
 * implementation here and an entry to {@link IntegrationMessageType}.
 */
public sealed interface IntegrationPayload
        permits ClaimSurveyRequestPayload, ClaimSurveyResultPayload {
}
