package com.insurance.insurancemgmt.integration.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;

/**
 * Upserts every configured partner definition into the {@code partner} table.
 * Runs only when {@code app.integration.enabled=true} (see
 * {@link IntegrationConfig}). Existing rows are updated from configuration so
 * the local X Bank entry keeps pointing at WireMock after a restart; secrets
 * are never written to the table.
 */
public class PartnerSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(PartnerSeeder.class);

    private final PartnerRepository repository;
    private final IntegrationProperties properties;

    public PartnerSeeder(PartnerRepository repository, IntegrationProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        seed();
    }

    /**
     * Inserts or updates all configured partners. Idempotent: calling it twice
     * leaves the same number of rows.
     */
    @Transactional
    public int seed() {
        IntegrationConfigurationValidator.validatePartners(properties.partners());
        int count = 0;
        for (IntegrationProperties.PartnerDefinition definition : properties.partners()) {
            seedOne(definition);
            count++;
        }
        return count;
    }

    private void seedOne(IntegrationProperties.PartnerDefinition definition) {
        String code = definition.code().trim().toUpperCase(Locale.ROOT);
        Partner partner = repository.findByCodeIgnoreCase(code).orElseGet(Partner::new);
        partner.setCode(code);
        partner.setName(definition.name().trim());
        partner.setEnabled(definition.enabled());
        partner.setBaseUrl(stripTrailingSlash(definition.baseUrl().trim()));
        partner.setConnectTimeoutMs(definition.connectTimeoutMs());
        partner.setReadTimeoutMs(definition.readTimeoutMs());
        partner.setCallbackTimeoutSeconds(definition.callbackTimeoutSeconds());
        partner.setSchemaVersion(definition.schemaVersion());
        partner.setAuthType(definition.authType());
        partner.setActiveKeyId(definition.activeKeyId().trim());
        partner.setNextKeyId(definition.nextKeyId() == null ? null : definition.nextKeyId().trim());
        repository.save(partner);
        log.info("Seeded partner {} ({}) endpoint={} schemaVersion={} authType={} activeKeyId={}",
                code, Boolean.TRUE.equals(partner.getEnabled()) ? "enabled" : "disabled",
                partner.getBaseUrl(), partner.getSchemaVersion(), partner.getAuthType(),
                partner.getActiveKeyId());
    }

    private String stripTrailingSlash(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '/') {
            end--;
        }
        return value.substring(0, end);
    }
}
