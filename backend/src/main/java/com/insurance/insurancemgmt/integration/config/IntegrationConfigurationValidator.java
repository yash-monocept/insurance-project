package com.insurance.insurancemgmt.integration.config;

import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Fail-fast validation of the integration configuration (M12). Runs when the
 * integration feature flag is enabled, before the partner seeder touches the
 * database, so a misconfigured deployment cannot start in a half-working
 * (silently rejecting every signature or callback) state.
 *
 * <p>Error messages name the offending partner/property but never include
 * secret values.</p>
 */
public final class IntegrationConfigurationValidator {

    private IntegrationConfigurationValidator() {
    }

    public static void validate(IntegrationProperties properties) {
        validatePartners(properties.partners());
        validateLambda(properties.lambda());
    }

    public static void validatePartners(List<IntegrationProperties.PartnerDefinition> partners) {
        Set<String> codes = new HashSet<>();
        for (IntegrationProperties.PartnerDefinition definition : partners) {
            validatePartner(definition);
            String normalizedCode = definition.code().trim().toUpperCase(Locale.ROOT);
            if (!codes.add(normalizedCode)) {
                throw new IllegalStateException(
                        "Duplicate partner code in app.integration.partners: " + normalizedCode);
            }
        }
    }

    public static void validatePartner(IntegrationProperties.PartnerDefinition definition) {
        if (isBlank(definition.code())) {
            throw new IllegalStateException("Partner definition requires code");
        }
        String code = definition.code().trim();
        if (isBlank(definition.name())) {
            throw new IllegalStateException("Partner " + code + " requires name");
        }
        if (isBlank(definition.baseUrl())) {
            throw new IllegalStateException("Partner " + code + " requires baseUrl");
        }
        validateBaseUrl(code, definition.baseUrl().trim());
        if (isBlank(definition.activeKeyId())) {
            throw new IllegalStateException("Partner " + code + " requires activeKeyId");
        }
        boolean hasNextKeyId = !isBlank(definition.nextKeyId());
        boolean hasNextSecret = !isBlank(definition.nextKeySecret());
        if (hasNextKeyId && !hasNextSecret) {
            throw new IllegalStateException(
                    "Partner " + code + " requires nextKeySecret when nextKeyId is set");
        }
        if (!hasNextKeyId && hasNextSecret) {
            throw new IllegalStateException(
                    "Partner " + code + " requires nextKeyId when nextKeySecret is set");
        }
        if (definition.enabled()) {
            if (isBlank(definition.activeKeySecret())) {
                throw new IllegalStateException(
                        "Partner " + code + " requires activeKeySecret when enabled");
            }
            if (hasNextKeyId && definition.nextKeyId().trim()
                    .equalsIgnoreCase(definition.activeKeyId().trim())) {
                throw new IllegalStateException(
                        "Partner " + code + " nextKeyId must differ from activeKeyId");
            }
        }
    }

    public static void validateLambda(IntegrationProperties.Lambda lambda) {
        if (lambda == null || isBlank(lambda.keyId()) || isBlank(lambda.secret())) {
            throw new IllegalStateException(
                    "Integration enabled requires app.integration.lambda.key-id and "
                            + "app.integration.lambda.secret for the Lambda callback service credential");
        }
    }

    private static void validateBaseUrl(String code, String baseUrl) {
        URI uri;
        try {
            uri = URI.create(baseUrl);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("Partner " + code + " has an invalid baseUrl", ex);
        }
        String scheme = uri.getScheme();
        if (scheme == null
                || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                || isBlank(uri.getHost())
                || uri.getUserInfo() != null) {
            throw new IllegalStateException(
                    "Partner " + code + " requires an absolute http(s) baseUrl without embedded credentials");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
