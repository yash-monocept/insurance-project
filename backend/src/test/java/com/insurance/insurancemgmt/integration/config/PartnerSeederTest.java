package com.insurance.insurancemgmt.integration.config;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PartnerSeederTest {

    private final PartnerRepository repository = mock(PartnerRepository.class);

    private IntegrationProperties properties(IntegrationProperties.PartnerDefinition... definitions) {
        return new IntegrationProperties(true, List.of(definitions),
            new IntegrationProperties.Resilience(0, 0, 0, 0, 0, 0, 0, 0, 0, 0));
    }

    private IntegrationProperties.PartnerDefinition definition(String code, String baseUrl) {
        return new IntegrationProperties.PartnerDefinition(
                code, "X Bank", true, baseUrl,
                2000, 5000, 1800, "1.0", PartnerAuthType.HMAC_SHA256,
                "xbank-2026-01", "", "active-secret", "");
    }

    @Test
    void insertsMissingPartnerWithNormalizedFieldsAndNoSecrets() {
        when(repository.findByCodeIgnoreCase("XBANK")).thenReturn(Optional.empty());
        when(repository.save(any(Partner.class))).thenAnswer(invocation -> invocation.getArgument(0));
        PartnerSeeder seeder = new PartnerSeeder(repository, properties(
                definition(" xbank ", "http://localhost:8090/")));

        int seeded = seeder.seed();

        assertThat(seeded).isEqualTo(1);
        ArgumentCaptor<Partner> captor = ArgumentCaptor.forClass(Partner.class);
        verify(repository).save(captor.capture());
        Partner saved = captor.getValue();
        assertThat(saved.getCode()).isEqualTo("XBANK");
        assertThat(saved.getName()).isEqualTo("X Bank");
        assertThat(saved.getEnabled()).isTrue();
        assertThat(saved.getBaseUrl()).isEqualTo("http://localhost:8090");
        assertThat(saved.getConnectTimeoutMs()).isEqualTo(2000);
        assertThat(saved.getReadTimeoutMs()).isEqualTo(5000);
        assertThat(saved.getCallbackTimeoutSeconds()).isEqualTo(1800);
        assertThat(saved.getSchemaVersion()).isEqualTo("1.0");
        assertThat(saved.getAuthType()).isEqualTo(PartnerAuthType.HMAC_SHA256);
        assertThat(saved.getActiveKeyId()).isEqualTo("xbank-2026-01");
        assertThat(saved.getNextKeyId()).isNull();
    }

    @Test
    void updatesAnExistingPartnerInPlaceInsteadOfCreatingADuplicate() {
        Partner existing = new Partner();
        existing.setId(42L);
        existing.setCode("XBANK");
        existing.setBaseUrl("http://old-host");
        when(repository.findByCodeIgnoreCase("XBANK")).thenReturn(Optional.of(existing));
        when(repository.save(any(Partner.class))).thenAnswer(invocation -> invocation.getArgument(0));
        PartnerSeeder seeder = new PartnerSeeder(repository, properties(
                definition("XBANK", "http://localhost:9999")));

        seeder.seed();

        verify(repository).save(existing);
        assertThat(existing.getId()).isEqualTo(42L);
        assertThat(existing.getBaseUrl()).isEqualTo("http://localhost:9999");
    }

    @Test
    void rejectsIncompletePartnerDefinitionsBeforeSaving() {
        PartnerSeeder seeder = new PartnerSeeder(repository, properties(
                new IntegrationProperties.PartnerDefinition(
                        "XBANK", "X Bank", true, "http://localhost:8090",
                        2000, 5000, 1800, "1.0", PartnerAuthType.HMAC_SHA256,
                        "", null, null, null)));

        assertThatThrownBy(seeder::seed)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("activeKeyId");
        verify(repository, never()).save(any(Partner.class));
    }

    @Test
    void validatesEveryPartnerBeforeSavingAnyRow() {
        IntegrationProperties.PartnerDefinition valid = definition("XBANK", "http://localhost:8090");
        IntegrationProperties.PartnerDefinition invalid = definition("OTHERBANK", "ftp://bad-host");
        PartnerSeeder seeder = new PartnerSeeder(repository, properties(valid, invalid));

        assertThatThrownBy(seeder::seed)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("OTHERBANK")
                .hasMessageContaining("baseUrl");
        verify(repository, never()).findByCodeIgnoreCase(any());
        verify(repository, never()).save(any(Partner.class));
    }

    @Test
    void rejectsEnabledPartnerWithoutSigningSecret() {
        IntegrationProperties.PartnerDefinition definition = new IntegrationProperties.PartnerDefinition(
                "XBANK", "X Bank", true, "http://localhost:8090",
                2000, 5000, 1800, "1.0", PartnerAuthType.HMAC_SHA256,
                "xbank-2026-01", "", "", "");
        PartnerSeeder seeder = new PartnerSeeder(repository, properties(definition));

        assertThatThrownBy(seeder::seed)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("activeKeySecret");
        verify(repository, never()).save(any(Partner.class));
    }
}
