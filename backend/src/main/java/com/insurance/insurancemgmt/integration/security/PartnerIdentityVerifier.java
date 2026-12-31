package com.insurance.insurancemgmt.integration.security;

import com.insurance.insurancemgmt.integration.envelope.Actor;
import com.insurance.insurancemgmt.integration.envelope.ActorType;
import com.insurance.insurancemgmt.integration.envelope.IntegrationEnvelope;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorDetail;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.envelope.RequestMetadata;

import java.util.List;
import java.util.Locale;

/**
 * Compares the audit assertions in an envelope with the identity established
 * by the trust layer (ADR-0003).
 *
 * <p>{@code request.metadata.company} and {@code request.metadata.actor} are
 * audit fields, never authority: the partner comes from the verified HMAC key.
 * Any disagreement is rejected with {@code IDENTITY_MISMATCH} (403).</p>
 */
public class PartnerIdentityVerifier {

    public void verify(String authenticatedPartnerCode, IntegrationEnvelope envelope) {
        if (authenticatedPartnerCode == null || authenticatedPartnerCode.isBlank()) {
            throw mismatch(null, "request.metadata", "authenticated partner is required");
        }
        if (envelope == null || envelope.header() == null
                || envelope.request() == null || envelope.request().metadata() == null) {
            throw mismatch(null, "request.metadata", "is required for identity verification");
        }
        String correlationId = envelope.header().correlationId() == null
                ? null : envelope.header().correlationId().toString();
        RequestMetadata metadata = envelope.request().metadata();

        if (metadata.company() == null
                || !authenticatedPartnerCode.equalsIgnoreCase(metadata.company())) {
            throw mismatch(correlationId, "request.metadata.company",
                    "must match the authenticated partner " + authenticatedPartnerCode);
        }

        Actor actor = metadata.actor();
        String expectedActorId = authenticatedPartnerCode.toUpperCase(Locale.ROOT) + ":CALLBACK";
        if (actor == null || actor.type() != ActorType.SERVICE
                || actor.id() == null || !expectedActorId.equalsIgnoreCase(actor.id())) {
            throw mismatch(correlationId, "request.metadata.actor",
                    "must be the partner service actor " + expectedActorId);
        }
    }

    private IntegrationException mismatch(String correlationId, String field, String issue) {
        return new IntegrationException(
                IntegrationErrorCode.IDENTITY_MISMATCH,
                "Partner identity does not match the authenticated credential",
                correlationId,
                List.of(new IntegrationErrorDetail(field, issue)));
    }
}
