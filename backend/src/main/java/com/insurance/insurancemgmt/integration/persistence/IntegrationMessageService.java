package com.insurance.insurancemgmt.integration.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import com.insurance.insurancemgmt.integration.envelope.EnvelopeHeader;
import com.insurance.insurancemgmt.integration.envelope.IntegrationEnvelope;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Persists raw inbound messages for audit and message-level dedupe
 * (ADR-0006). The unique {@code (partner_code, message_id)} constraint is
 * enforced by the database; a duplicate insert raises
 * {@code DataIntegrityViolationException}.
 */
public class IntegrationMessageService {

    private final IntegrationMessageRepository messageRepository;
    private final Clock clock;

    public IntegrationMessageService(IntegrationMessageRepository messageRepository, Clock clock) {
        this.messageRepository = Objects.requireNonNull(messageRepository, "messageRepository");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Transactional
    public IntegrationMessage recordInbound(String partnerCode, IntegrationEnvelope envelope,
                                            JsonNode rawPayload) {
        Objects.requireNonNull(envelope, "envelope");
        EnvelopeHeader header = Objects.requireNonNull(envelope.header(), "envelope.header");
        IntegrationMessage message = new IntegrationMessage(
                header.messageId(),
                normalizePartnerCode(partnerCode),
                header.correlationId(),
                header.causationId(),
                header.messageType(),
                header.schemaVersion(),
                header.idempotencyKey(),
                Objects.requireNonNull(rawPayload, "rawPayload"),
                clock.instant());
        return messageRepository.saveAndFlush(message);
    }

    @Transactional(readOnly = true)
    public Optional<IntegrationMessage> findMessage(String partnerCode, UUID messageId) {
        if (partnerCode == null || messageId == null) {
            return Optional.empty();
        }
        return messageRepository.findByPartnerCodeAndMessageId(
                normalizePartnerCode(partnerCode), messageId);
    }

    @Transactional(readOnly = true)
    public boolean isDuplicate(String partnerCode, UUID messageId) {
        if (partnerCode == null || messageId == null) {
            return false;
        }
        return messageRepository.existsByPartnerCodeAndMessageId(
                normalizePartnerCode(partnerCode), messageId);
    }

    @Transactional(readOnly = true)
    public List<IntegrationMessage> findByCorrelationId(UUID correlationId) {
        if (correlationId == null) {
            return List.of();
        }
        return messageRepository.findByCorrelationId(correlationId);
    }

    private String normalizePartnerCode(String partnerCode) {
        if (partnerCode == null || partnerCode.isBlank()) {
            throw new IllegalArgumentException("partnerCode must not be blank");
        }
        return partnerCode.trim().toUpperCase(Locale.ROOT);
    }
}
