package com.insurance.insurancemgmt.integration.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, Long> {

    Optional<IdempotencyKey> findByPartnerCodeAndIdempotencyKey(String partnerCode, String idempotencyKey);
}
