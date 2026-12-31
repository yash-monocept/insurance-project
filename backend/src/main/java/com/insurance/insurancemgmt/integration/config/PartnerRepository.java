package com.insurance.insurancemgmt.integration.config;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PartnerRepository extends JpaRepository<Partner, Long> {

    Optional<Partner> findByCodeIgnoreCase(String code);

    /**
     * Finds partners whose active or next key id matches the presented key
     * id. The same value is passed for both parameters to express
     * {@code active_key_id = ? OR next_key_id = ?}.
     */
    List<Partner> findByActiveKeyIdOrNextKeyId(String activeKeyId, String nextKeyId);
}
