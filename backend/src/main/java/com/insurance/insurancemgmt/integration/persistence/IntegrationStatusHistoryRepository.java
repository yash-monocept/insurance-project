package com.insurance.insurancemgmt.integration.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface IntegrationStatusHistoryRepository extends JpaRepository<IntegrationStatusHistory, Long> {

    List<IntegrationStatusHistory> findByRequest_IdOrderByChangedAtAscIdAsc(Long requestId);

    List<IntegrationStatusHistory> findByRequest_CorrelationIdOrderByChangedAtAscIdAsc(UUID correlationId);
}
