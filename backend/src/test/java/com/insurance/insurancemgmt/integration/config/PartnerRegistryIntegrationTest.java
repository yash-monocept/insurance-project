package com.insurance.insurancemgmt.integration.config;

import com.insurance.insurancemgmt.integration.envelope.EnvelopeValidator;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Boots the real application with the integration flag on and an isolated H2
 * database to prove configuration binding, XBANK seeding, idempotency and the
 * registry against the {@code partner} table.
 */
@SpringBootTest(properties = {
        "app.integration.enabled=true",
        "spring.datasource.url=jdbc:h2:mem:partner_registry_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;NON_KEYWORDS=USER,VALUE",
        // Placeholders in application.properties resolve from these values. The
        // partner list itself stays in one property source, because Spring Boot
        // replaces (does not merge) lists from a higher-precedence source.
        "XBANK_NEXT_KEY_ID=xbank-2026-02",
        "XBANK_ACTIVE_KEY_SECRET=active-secret-for-test",
        "XBANK_NEXT_KEY_SECRET=next-secret-for-test"
})
class PartnerRegistryIntegrationTest {

    @Autowired private IntegrationProperties properties;
    @Autowired private PartnerRepository partnerRepository;
    @Autowired private PartnerRegistry partnerRegistry;
    @Autowired private PartnerSeeder partnerSeeder;
    @Autowired private EnvelopeValidator envelopeValidator;

    @Test
    void seedsXbankPointingAtWireMockWithPerPartnerSettings() {
        assertThat(envelopeValidator).isNotNull();
        assertThat(properties.isEnabled()).isTrue();
        assertThat(properties.partners()).hasSize(1);

        Partner xbank = partnerRepository.findByCodeIgnoreCase("XBANK").orElseThrow();
        assertThat(xbank.getName()).isEqualTo("X Bank (motor survey partner)");
        assertThat(xbank.getEnabled()).isTrue();
        assertThat(xbank.getBaseUrl()).isEqualTo("http://localhost:8090");
        assertThat(xbank.getConnectTimeoutMs()).isEqualTo(2000);
        assertThat(xbank.getReadTimeoutMs()).isEqualTo(5000);
        assertThat(xbank.getCallbackTimeoutSeconds()).isEqualTo(1800);
        assertThat(xbank.getSchemaVersion()).isEqualTo("1.0");
        assertThat(xbank.getAuthType()).isEqualTo(PartnerAuthType.HMAC_SHA256);
        assertThat(xbank.getActiveKeyId()).isEqualTo("xbank-2026-01");
        assertThat(xbank.getNextKeyId()).isEqualTo("xbank-2026-02");
        assertThat(xbank.getCreatedDate()).isNotNull();
        assertThat(xbank.getUpdatedDate()).isNotNull();

        Partner resolved = partnerRegistry.requireEnabled("xbank");
        assertThat(resolved.getId()).isEqualTo(xbank.getId());
        assertThat(resolved.getCode()).isEqualTo("XBANK");
        assertThat(partnerRegistry.secretFor("XBANK", "xbank-2026-01"))
                .contains("active-secret-for-test");
        assertThat(partnerRegistry.secretFor("XBANK", "xbank-2026-02"))
                .contains("next-secret-for-test");
    }

    @Test
    void seedingIsIdempotentAndUpdatesTheExistingRow() {
        long initialCount = partnerRepository.count();

        int processed = partnerSeeder.seed();

        assertThat(processed).isEqualTo(properties.partners().size());
        assertThat(partnerRepository.count()).isEqualTo(initialCount);
        assertThat(partnerRepository.findAll().stream()
                .filter(partner -> "XBANK".equals(partner.getCode()))
                .count()).isEqualTo(1);
    }

    @Test
    void disabledPartnersCannotBeResolvedThroughTheRegistry() {
        Partner disabled = new Partner();
        disabled.setCode("DISABLED_BANK");
        disabled.setName("Disabled Bank");
        disabled.setEnabled(false);
        disabled.setBaseUrl("http://localhost:9998");
        disabled.setConnectTimeoutMs(2000);
        disabled.setReadTimeoutMs(5000);
        disabled.setCallbackTimeoutSeconds(1800);
        disabled.setSchemaVersion("1.0");
        disabled.setAuthType(PartnerAuthType.HMAC_SHA256);
        disabled.setActiveKeyId("disabled-key-1");
        partnerRepository.save(disabled);

        assertThatThrownBy(() -> partnerRegistry.requireEnabled("DISABLED_BANK"))
                .isInstanceOfSatisfying(IntegrationException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(IntegrationErrorCode.UNKNOWN_PARTNER));
    }
}
