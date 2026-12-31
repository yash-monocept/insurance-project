package com.insurance.insurancemgmt.integration.envelope;

import java.util.Set;

/**
 * Registered partner integration message types and the schema versions each
 * supports. A new type adds an entry here; removing or breaking an existing
 * version requires a new major version (ADR-0001).
 */
public enum IntegrationMessageType {

    CLAIM_SURVEY_REQUEST(
            "CLAIM.SURVEY.REQUEST",
            Set.of("1.0"),
            ClaimSurveyRequestPayload.class),
    CLAIM_SURVEY_RESULT(
            "CLAIM.SURVEY.RESULT",
            Set.of("1.0"),
            ClaimSurveyResultPayload.class);

    private final String wireName;
    private final Set<String> supportedVersions;
    private final Class<? extends IntegrationPayload> payloadType;

    IntegrationMessageType(String wireName, Set<String> supportedVersions,
                           Class<? extends IntegrationPayload> payloadType) {
        this.wireName = wireName;
        this.supportedVersions = supportedVersions;
        this.payloadType = payloadType;
    }

    public String wireName() {
        return wireName;
    }

    public Set<String> supportedVersions() {
        return supportedVersions;
    }

    public boolean supportsVersion(String schemaVersion) {
        return schemaVersion != null && supportedVersions.contains(schemaVersion);
    }

    public Class<? extends IntegrationPayload> payloadType() {
        return payloadType;
    }
}
