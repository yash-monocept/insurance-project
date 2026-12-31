package com.insurance.insurancemgmt.integration.client;

import com.insurance.insurancemgmt.integration.config.Partner;

import java.util.UUID;

/**
 * Outbound partner boundary (M5). Implementations sign each attempt with the
 * partner's active HMAC key and translate transport/protocol failures into
 * {@link PartnerClientException} carrying a stable contract error code.
 */
public interface PartnerClient {

    /**
     * Submits a validated {@code CLAIM.SURVEY.REQUEST} envelope.
     *
     * @param partner       enabled partner row with base URL and timeouts
     * @param keyId         active signing key id
     * @param signingSecret secret material for {@code keyId}
     * @param rawBody       exact JSON body bytes to sign and send
     * @param correlationId business correlation id for logging/header
     */
    PartnerSubmitResult submit(Partner partner, String keyId, String signingSecret,
                               byte[] rawBody, UUID correlationId);
}
