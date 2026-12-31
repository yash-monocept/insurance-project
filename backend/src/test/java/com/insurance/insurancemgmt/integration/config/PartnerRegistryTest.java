package com.insurance.insurancemgmt.integration.config;

import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PartnerRegistryTest {

    private final PartnerRepository repository = mock(PartnerRepository.class);

    private IntegrationProperties properties() {
        return new IntegrationProperties(true, List.of(new IntegrationProperties.PartnerDefinition(
                "XBANK", "X Bank", true, "http://localhost:8090",
                2000, 5000, 1800, "1.0", PartnerAuthType.HMAC_SHA256,
                "xbank-2026-01", "xbank-2026-02",
                "active-secret", "next-secret")),
            new IntegrationProperties.Resilience(0, 0, 0, 0, 0, 0, 0, 0, 0, 0));
    }

    private Partner partner(String code, boolean enabled) {
        Partner partner = new Partner();
        partner.setCode(code);
        partner.setName("Partner " + code);
        partner.setEnabled(enabled);
        partner.setBaseUrl("http://localhost:8090");
        partner.setConnectTimeoutMs(2000);
        partner.setReadTimeoutMs(5000);
        partner.setCallbackTimeoutSeconds(1800);
        partner.setSchemaVersion("1.0");
        partner.setAuthType(PartnerAuthType.HMAC_SHA256);
        partner.setActiveKeyId("key-1");
        return partner;
    }

    @Test
    void findsPartnersCaseInsensitivelyAndTrimsTheCode() {
        Partner xbank = partner("XBANK", true);
        when(repository.findByCodeIgnoreCase(anyString())).thenAnswer(invocation ->
                "XBANK".equalsIgnoreCase(invocation.getArgument(0, String.class))
                        ? Optional.of(xbank) : Optional.empty());
        PartnerRegistry registry = new PartnerRegistry(repository, properties());

        assertThat(registry.findByCode(" xbank ")).contains(xbank);
        assertThat(registry.findByCode(null)).isEmpty();
        assertThat(registry.findByCode("  ")).isEmpty();
        assertThat(registry.requireEnabled("xbank")).isSameAs(xbank);
    }

    @Test
    void treatsMissingAndDisabledPartnersAsUnknownPartner() {
        Partner disabled = partner("DISABLED", false);
        when(repository.findByCodeIgnoreCase("DISABLED")).thenReturn(Optional.of(disabled));
        when(repository.findByCodeIgnoreCase("MISSING")).thenReturn(Optional.empty());
        PartnerRegistry registry = new PartnerRegistry(repository, properties());

        for (String code : List.of("DISABLED", "MISSING")) {
            assertThatThrownBy(() -> registry.requireEnabled(code))
                    .isInstanceOfSatisfying(IntegrationException.class, ex -> {
                        assertThat(ex.getCode()).isEqualTo(IntegrationErrorCode.UNKNOWN_PARTNER);
                        assertThat(ex.getDetails()).isNotEmpty();
                    });
        }
    }

    @Test
    void resolvesOnlyTheActiveAndNextConfiguredSecrets() {
        PartnerRegistry registry = new PartnerRegistry(repository, properties());

        assertThat(registry.secretFor("XBANK", "xbank-2026-01")).contains("active-secret");
        assertThat(registry.secretFor("xbank", "xbank-2026-02")).contains("next-secret");
        assertThat(registry.secretFor("XBANK", "retired-key")).isEmpty();
        assertThat(registry.secretFor("XBANK", null)).isEmpty();
        assertThat(registry.secretFor("OTHER", "xbank-2026-01")).isEmpty();
    }

    @Test
    void listsAllRegisteredPartners() {
        Partner xbank = partner("XBANK", true);
        when(repository.findAll()).thenReturn(List.of(xbank));
        PartnerRegistry registry = new PartnerRegistry(repository, properties());

        assertThat(registry.listAll()).containsExactly(xbank);
    }

    @Test
    void resolvesActiveAndNextKeysForEnabledPartners() {
        Partner xbank = partner("XBANK", true);
        xbank.setActiveKeyId("xbank-2026-01");
        xbank.setNextKeyId("xbank-2026-02");
        when(repository.findByActiveKeyIdOrNextKeyId("xbank-2026-01", "xbank-2026-01"))
                .thenReturn(List.of(xbank));
        when(repository.findByActiveKeyIdOrNextKeyId("xbank-2026-02", "xbank-2026-02"))
                .thenReturn(List.of(xbank));
        PartnerRegistry registry = new PartnerRegistry(repository, properties());

        PartnerKey active = registry.resolveKey(" xbank-2026-01 ").orElseThrow();
        assertThat(active.partner()).isSameAs(xbank);
        assertThat(active.keyId()).isEqualTo("xbank-2026-01");
        assertThat(active.secret()).isEqualTo("active-secret");
        assertThat(active.partnerCode()).isEqualTo("XBANK");

        PartnerKey next = registry.resolveKey("xbank-2026-02").orElseThrow();
        assertThat(next.keyId()).isEqualTo("xbank-2026-02");
        assertThat(next.secret()).isEqualTo("next-secret");
    }

    @Test
    void resolveKeyRejectsBlankUnknownDisabledAndSecretlessKeys() {
        Partner disabled = partner("DISABLED", false);
        when(repository.findByActiveKeyIdOrNextKeyId("disabled", "disabled"))
                .thenReturn(List.of(disabled));
        PartnerRegistry registry = new PartnerRegistry(repository, properties());

        assertThat(registry.resolveKey(null)).isEmpty();
        assertThat(registry.resolveKey("   ")).isEmpty();
        verify(repository, never()).findByActiveKeyIdOrNextKeyId(null, null);

        assertThat(registry.resolveKey("disabled")).isEmpty();
        assertThat(registry.resolveKey("retired-key")).isEmpty();
        assertThat(registry.resolveKey("xbank-without-secret")).isEmpty();
    }

    @Test
    void resolveKeyRejectsAmbiguousKeyIdsSharedAcrossEnabledPartners() {
        Partner first = partner("XBANK", true);
        Partner second = partner("OTHER", true);
        when(repository.findByActiveKeyIdOrNextKeyId("xbank-2026-01", "xbank-2026-01"))
                .thenReturn(List.of(first, second));
        IntegrationProperties shared = new IntegrationProperties(true, List.of(
                definition("XBANK", "xbank-2026-01", "active-secret", null, null),
                definition("OTHER", "xbank-2026-01", "other-secret", null, null)),
            new IntegrationProperties.Resilience(0, 0, 0, 0, 0, 0, 0, 0, 0, 0));
        PartnerRegistry registry = new PartnerRegistry(repository, shared);

        assertThat(registry.resolveKey("xbank-2026-01")).isEmpty();
    }

    @Test
    void resolveKeyTreatsMissingConfiguredSecretAsUnusable() {
        Partner xbank = partner("XBANK", true);
        when(repository.findByActiveKeyIdOrNextKeyId("xbank-2026-01", "xbank-2026-01"))
                .thenReturn(List.of(xbank));
        IntegrationProperties secretless = new IntegrationProperties(true, List.of(
                definition("XBANK", "xbank-2026-01", null, null, null)),
            new IntegrationProperties.Resilience(0, 0, 0, 0, 0, 0, 0, 0, 0, 0));
        PartnerRegistry registry = new PartnerRegistry(repository, secretless);

        assertThat(registry.resolveKey("xbank-2026-01")).isEmpty();
    }

    @Test
    void partnerKeyMasksSecretInToStringAndValidatesRequiredFields() {
        Partner xbank = partner("XBANK", true);
        PartnerKey key = new PartnerKey(xbank, "xbank-2026-01", "super-secret-value");

        assertThat(key.toString())
                .contains("XBANK", "xbank-2026-01", "***")
                .doesNotContain("super-secret-value");
        assertThatThrownBy(() -> new PartnerKey(null, "key", "secret"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PartnerKey(xbank, " ", "secret"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PartnerKey(xbank, "key", " "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private IntegrationProperties.PartnerDefinition definition(
            String code, String activeKeyId, String activeSecret,
            String nextKeyId, String nextSecret) {
        return new IntegrationProperties.PartnerDefinition(
                code, "Partner " + code, true, "http://localhost:8090",
                2000, 5000, 1800, "1.0", PartnerAuthType.HMAC_SHA256,
                activeKeyId, nextKeyId, activeSecret, nextSecret);
    }
}
