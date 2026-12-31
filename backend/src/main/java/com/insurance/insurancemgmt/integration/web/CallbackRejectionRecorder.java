package com.insurance.insurancemgmt.integration.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.insurance.insurancemgmt.integration.envelope.IntegrationEnvelope;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.persistence.IntegrationMessageService;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/**
 * Records rejected inbound callback messages in their own transaction,
 * separate from the main callback processing (M7/M9, ADR-0005/ADR-0006).
 *
 * <p>This is a separate bean so {@link Propagation#REQUIRES_NEW} is applied by
 * the Spring proxy. A rejection in the main transaction rolls that transaction
 * back, but the raw inbound message is still kept for audit where possible.
 * Recording is best-effort: callers swallow any secondary failure so the
 * original contract error is never masked.</p>
 */
public class CallbackRejectionRecorder {

    private final IntegrationMessageService messageService;
    private final ObjectMapper objectMapper;

    public CallbackRejectionRecorder(IntegrationMessageService messageService,
                                     ObjectMapper objectMapper) {
        this.messageService = Objects.requireNonNull(messageService, "messageService");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordRejection(String partnerCode, IntegrationEnvelope envelope,
                                IntegrationException rejection, byte[] rawBody) {
        if (envelope == null || rawBody == null || rawBody.length == 0) {
            return;
        }
        JsonNode rawPayload;
        try {
            rawPayload = objectMapper.readTree(rawBody);
        } catch (Exception ex) {
            return;
        }
        // Let duplicate-key / persistence failures roll back this independent
        // transaction; the orchestrator catches and ignores them.
        messageService.recordInbound(partnerCode, envelope, rawPayload);
    }
}
