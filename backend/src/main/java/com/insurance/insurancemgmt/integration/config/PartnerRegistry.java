package com.insurance.insurancemgmt.integration.config;

import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorDetail;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;

import java.util.List;
import java.util.Optional;

/**
 * Reads registered partners and resolves configured signing secrets by key id.
 * The partner row is the runtime registry; secrets stay in configuration
 * (environment/secret storage) and are looked up here (ADR-0003).
 */
public class PartnerRegistry {

    private final PartnerRepository repository;
    private final IntegrationProperties properties;

    public PartnerRegistry(PartnerRepository repository, IntegrationProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    public Optional<Partner> findByCode(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        return repository.findByCodeIgnoreCase(code.trim());
    }

    /**
     * Returns the enabled partner or fails with {@code UNKNOWN_PARTNER}.
     * Disabled partners are treated exactly like unknown partners so callers
     * cannot distinguish them.
     */
    public Partner requireEnabled(String code) {
        Partner partner = findByCode(code).orElseThrow(() -> unknownPartner(code));
        if (!Boolean.TRUE.equals(partner.getEnabled())) {
            throw unknownPartner(code);
        }
        return partner;
    }

    public List<Partner> listAll() {
        return repository.findAll();
    }

    /**
     * Resolves a presented partner key id to an enabled partner and its
     * configured secret. Only the active and next key ids of a partner row
     * are eligible, and a key without configured secret material is treated
     * as unusable (callers map that to {@code UNKNOWN_PARTNER}).
     *
     * <p>If the same key id resolves to more than one enabled partner the
     * credential is ambiguous and rejected rather than picking one.</p>
     */
    public Optional<PartnerKey> resolveKey(String keyId) {
        if (keyId == null || keyId.isBlank()) {
            return Optional.empty();
        }
        String normalizedKeyId = keyId.trim();
        PartnerKey match = null;
        for (Partner partner : repository.findByActiveKeyIdOrNextKeyId(normalizedKeyId, normalizedKeyId)) {
            if (!Boolean.TRUE.equals(partner.getEnabled())) {
                continue;
            }
            Optional<String> secret = secretFor(partner.getCode(), normalizedKeyId);
            if (secret.isEmpty()) {
                continue;
            }
            if (match != null) {
                // Do not guess between two enabled partners sharing a key id.
                return Optional.empty();
            }
            match = new PartnerKey(partner, normalizedKeyId, secret.get());
        }
        return Optional.ofNullable(match);
    }

    /**
     * Looks up the signing secret matching {@code keyId} for the partner.
     * Only the active key and the optional next (rotation) key are accepted.
     */
    public Optional<String> secretFor(String partnerCode, String keyId) {
        if (partnerCode == null || keyId == null || keyId.isBlank()) {
            return Optional.empty();
        }
        for (IntegrationProperties.PartnerDefinition definition : properties.partners()) {
            if (definition.code() == null || !definition.code().equalsIgnoreCase(partnerCode)) {
                continue;
            }
            if (keyId.equals(definition.activeKeyId())
                    && definition.activeKeySecret() != null
                    && !definition.activeKeySecret().isBlank()) {
                return Optional.of(definition.activeKeySecret());
            }
            if (definition.nextKeyId() != null && keyId.equals(definition.nextKeyId())
                    && definition.nextKeySecret() != null
                    && !definition.nextKeySecret().isBlank()) {
                return Optional.of(definition.nextKeySecret());
            }
        }
        return Optional.empty();
    }

    private IntegrationException unknownPartner(String code) {
        return new IntegrationException(
                IntegrationErrorCode.UNKNOWN_PARTNER,
                "Unknown or disabled partner: " + code,
                null,
                List.of(new IntegrationErrorDetail("company", "partner is not registered or is disabled")));
    }
}
