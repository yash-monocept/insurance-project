package com.insurance.insurancemgmt.integration.config;

import com.insurance.insurancemgmt.integration.envelope.EnvelopeValidator;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class IntegrationConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(IntegrationConfig.class)
            .withBean(PartnerRepository.class, () -> mock(PartnerRepository.class))
            .withPropertyValues(
                    "app.integration.partners[0].code=XBANK",
                    "app.integration.partners[0].name=X Bank",
                    "app.integration.partners[0].enabled=true",
                    "app.integration.partners[0].base-url=http://localhost:8090/",
                    "app.integration.partners[0].connect-timeout-ms=1500",
                    "app.integration.partners[0].read-timeout-ms=4000",
                    "app.integration.partners[0].callback-timeout-seconds=900",
                    "app.integration.partners[0].schema-version=1.0",
                    "app.integration.partners[0].auth-type=HMAC_SHA256",
                    "app.integration.partners[0].active-key-id=xbank-2026-01",
                    "app.integration.partners[0].next-key-id=xbank-2026-02",
                    "app.integration.partners[0].active-key-secret=active-secret-value",
                    "app.integration.partners[0].next-key-secret=next-secret-value",
                    "app.integration.lambda.key-id=lambda-test-key",
                    "app.integration.lambda.secret=lambda-test-secret");

    @Test
    void integrationBeansAreAbsentWhenDisabledByDefault() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(IntegrationProperties.class);
            assertThat(context).doesNotHaveBean(PartnerRegistry.class);
            assertThat(context).doesNotHaveBean(PartnerSeeder.class);
            assertThat(context).doesNotHaveBean(EnvelopeValidator.class);
        });
    }

    @Test
    void bindsPartnerDefinitionsWhenEnabledAndNeverPrintsSecrets() {
        runner.withPropertyValues("app.integration.enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(IntegrationProperties.class);
            assertThat(context).hasSingleBean(PartnerRegistry.class);
            assertThat(context).hasSingleBean(PartnerSeeder.class);
            assertThat(context).hasSingleBean(EnvelopeValidator.class);

            IntegrationProperties properties = context.getBean(IntegrationProperties.class);
            assertThat(properties.isEnabled()).isTrue();
            assertThat(properties.partners()).hasSize(1);
            IntegrationProperties.PartnerDefinition partner = properties.partners().get(0);
            assertThat(partner.code()).isEqualTo("XBANK");
            assertThat(partner.enabled()).isTrue();
            assertThat(partner.baseUrl()).isEqualTo("http://localhost:8090/");
            assertThat(partner.connectTimeoutMs()).isEqualTo(1500);
            assertThat(partner.readTimeoutMs()).isEqualTo(4000);
            assertThat(partner.callbackTimeoutSeconds()).isEqualTo(900);
            assertThat(partner.schemaVersion()).isEqualTo("1.0");
            assertThat(partner.authType()).isEqualTo(PartnerAuthType.HMAC_SHA256);
            assertThat(partner.activeKeyId()).isEqualTo("xbank-2026-01");
            assertThat(partner.nextKeyId()).isEqualTo("xbank-2026-02");
            assertThat(partner.activeKeySecret()).isEqualTo("active-secret-value");
            assertThat(partner.nextKeySecret()).isEqualTo("next-secret-value");

            assertThat(partner.toString())
                    .contains("activeKeySecret=***", "nextKeySecret=***")
                    .doesNotContain("active-secret-value", "next-secret-value");
            assertThat(properties.toString())
                    .contains("maxRequestBytes=65536", "secret=***")
                    .doesNotContain("active-secret-value", "next-secret-value",
                            "lambda-test-secret");
        });
    }

    @Test
    void startupFailsWhenEnabledPartnerHasNoSigningSecret() {
        runner.withPropertyValues(
                        "app.integration.enabled=true",
                        "app.integration.partners[0].active-key-secret=",
                        "app.integration.partners[0].next-key-id=",
                        "app.integration.partners[0].next-key-secret=")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasStackTraceContaining("activeKeySecret");
                });
    }

    @Test
    void startupFailsWhenLambdaServiceCredentialIsMissing() {
        runner.withPropertyValues(
                        "app.integration.enabled=true",
                        "app.integration.lambda.key-id=",
                        "app.integration.lambda.secret=")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasStackTraceContaining("app.integration.lambda.key-id");
                });
    }

    @Test
    void maxRequestBytesBindingNormalizesNonPositiveValues() {
        runner.withPropertyValues(
                        "app.integration.enabled=true",
                        "app.integration.max-request-bytes=1024")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(IntegrationProperties.class).maxRequestBytes())
                            .isEqualTo(1024);
                });
        IntegrationProperties properties = new IntegrationProperties();
        assertThat(properties.maxRequestBytes()).isEqualTo(65536);
        properties.setMaxRequestBytes(0);
        assertThat(properties.maxRequestBytes()).isEqualTo(65536);
        properties.setMaxRequestBytes(-5);
        assertThat(properties.maxRequestBytes()).isEqualTo(65536);
    }
}
