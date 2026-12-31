package com.insurance.insurancemgmt.integration.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface IntegrationMessageRepository extends JpaRepository<IntegrationMessage, Long> {

    Optional<IntegrationMessage> findByPartnerCodeAndMessageId(String partnerCode, UUID messageId);

    boolean existsByPartnerCodeAndMessageId(String partnerCode, UUID messageId);

    List<IntegrationMessage> findByCorrelationId(UUID correlationId);
}
