package com.insurance.insurancemgmt.integration.config;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IntegrationConfigurationValidatorTest {

    private static IntegrationProperties.PartnerDefinition definition(
            String code, boolean enabled, String baseUrl,
            String activeKeyId, String activeSecret, String nextKeyId, String nextSecret) {
        return new IntegrationProperties.PartnerDefinition(
                code, "Partner " + code, enabled, baseUrl,
                2000, 5000, 1800, "1.0", PartnerAuthType.HMAC_SHA256,
                activeKeyId, nextKeyId, activeSecret, nextSecret);
    }

    private static IntegrationProperties properties(
            IntegrationProperties.PartnerDefinition... definitions) {
        IntegrationProperties properties = new IntegrationProperties(true, List.of(definitions));
        IntegrationProperties.Lambda lambda = new IntegrationProperties.Lambda();
        lambda.setKeyId("lambda-test-key");
        lambda.setSecret("lambda-test-secret");
        properties.setLambda(lambda);
        return properties;
    }

    @Test
    void acceptsEnabledPartnerWithActiveAndNextKeysAndDisabledPartnerWithoutSecret() {
        IntegrationProperties properties = properties(
                definition("XBANK", true, "https://partner.example.com/api",
                        "key-1", "active-secret", "key-2", "next-secret"),
                definition("DISABLED_BANK", false, "http://localhost:9998",
                        "disabled-key", null, null, null));

        assertThatCode(() -> IntegrationConfigurationValidator.validate(properties))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsEnabledPartnerWithoutActiveSecretWithoutLeakingSecrets() {
        IntegrationProperties properties = properties(
                definition("XBANK", true, "http://localhost:8090",
                        "key-1", "  ", null, null));

        assertThatThrownBy(() -> IntegrationConfigurationValidator.validate(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("XBANK")
                .hasMessageContaining("activeKeySecret")
                .hasMessageNotContaining("lambda-test-secret");
    }

    @Test
    void requiresRotationKeyIdAndSecretToBeConfiguredTogether() {
        IntegrationProperties idOnly = properties(
                definition("XBANK", true, "http://localhost:8090",
                        "key-1", "active-secret", "key-2", null));
        assertThatThrownBy(() -> IntegrationConfigurationValidator.validate(idOnly))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("nextKeySecret");

        IntegrationProperties secretOnly = properties(
                definition("XBANK", true, "http://localhost:8090",
                        "key-1", "active-secret", null, "next-secret"));
        assertThatThrownBy(() -> IntegrationConfigurationValidator.validate(secretOnly))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("nextKeyId");

        IntegrationProperties reusedKey = properties(
                definition("XBANK", true, "http://localhost:8090",
                        "key-1", "active-secret", "KEY-1", "next-secret"));
        assertThatThrownBy(() -> IntegrationConfigurationValidator.validate(reusedKey))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must differ");
    }

    @Test
    void rejectsBlankOrUnsafeBaseUrls() {
        for (String baseUrl : new String[]{
                "",
                "localhost:8090",
                "ftp://partner.example.com",
                "http:///no-host",
                "http://user:password@partner.example.com",
                "not a url"}) {
            IntegrationProperties properties = properties(
                    definition("XBANK", true, baseUrl, "key-1", "active-secret", null, null));
            assertThatThrownBy(() -> IntegrationConfigurationValidator.validate(properties))
                    .as("baseUrl %s", baseUrl)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("baseUrl");
        }
    }

    @Test
    void rejectsDuplicatePartnerCodesIgnoringCase() {
        IntegrationProperties properties = properties(
                definition("XBANK", true, "http://localhost:8090",
                        "key-1", "active-secret", null, null),
                definition(" xbank ", false, "http://localhost:8091",
                        "key-2", null, null, null));

        assertThatThrownBy(() -> IntegrationConfigurationValidator.validate(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Duplicate partner code")
                .hasMessageContaining("XBANK");
    }

    @Test
    void rejectsMissingOrPartialLambdaServiceCredential() {
        IntegrationProperties properties = properties(
                definition("XBANK", true, "http://localhost:8090",
                        "key-1", "active-secret", null, null));

        assertThat(properties.lambda().toString())
                .contains("secret=***")
                .doesNotContain("lambda-test-secret");

        properties.lambda().setSecret("");
        assertThatThrownBy(() -> IntegrationConfigurationValidator.validate(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.integration.lambda.key-id")
                .hasMessageContaining("app.integration.lambda.secret")
                .hasMessageNotContaining("lambda-test-key");
        assertThat(properties.lambda().toString()).doesNotContain("lambda-test-secret");
    }

    @Test
    void rejectsWhitespaceSecretBindingAsMissing() {
        IntegrationProperties properties = properties();
        IntegrationProperties.PartnerDefinition partner = new IntegrationProperties.PartnerDefinition();
        partner.setCode("XBANK");
        partner.setName("X Bank");
        partner.setEnabled(true);
        partner.setBaseUrl("http://localhost:8090");
        partner.setActiveKeyId("key-1");
        partner.setActiveKeySecret("   ");
        properties.setPartners(List.of(partner));

        assertThat(properties.partners().get(0).activeKeySecret()).isNull();
        assertThatThrownBy(() -> IntegrationConfigurationValidator.validate(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("activeKeySecret");
    }

    @Test
    void propertiesToStringMasksPartnerAndLambdaSecrets() {
        IntegrationProperties properties = properties(
                definition("XBANK", true, "http://localhost:8090",
                        "key-1", "super-active-secret", "key-2", "super-next-secret"));

        assertThat(properties.toString())
                .contains("activeKeySecret=***", "nextKeySecret=***", "secret=***")
                .doesNotContain("super-active-secret", "super-next-secret",
                        "lambda-test-secret");
    }
}
