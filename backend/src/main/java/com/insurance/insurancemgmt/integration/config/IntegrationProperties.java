package com.insurance.insurancemgmt.integration.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Configuration for the partner integration (M2).
 *
 * <p>Disabled by default ({@code app.integration.enabled=false}). Partner
 * definitions are declarative so the same code can serve X Bank locally
 * (WireMock) or in a deployed environment. Key material is supplied here from
 * environment variables and is never persisted in the {@code partner} table;
 * {@link #toString()} masks it.</p>
 */
@ConfigurationProperties(prefix = "app.integration")
public class IntegrationProperties {

    /** Default bound for inbound integration request bodies (M12): 64 KiB. */
    public static final int DEFAULT_MAX_REQUEST_BYTES = 65_536;

    private boolean enabled;
    private int maxRequestBytes = DEFAULT_MAX_REQUEST_BYTES;
    private List<PartnerDefinition> partners = new ArrayList<>();
    private Resilience resilience = new Resilience();
    private Lambda lambda = new Lambda();

    public IntegrationProperties() {
    }

    public IntegrationProperties(boolean enabled, List<PartnerDefinition> partners) {
        this.enabled = enabled;
        this.partners = partners == null ? List.of() : List.copyOf(partners);
        this.resilience = new Resilience();
    }

    public IntegrationProperties(boolean enabled, List<PartnerDefinition> partners, Resilience resilience) {
        this.enabled = enabled;
        this.partners = partners == null ? List.of() : List.copyOf(partners);
        this.resilience = resilience == null ? new Resilience() : resilience;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int maxRequestBytes() {
        return maxRequestBytes;
    }

    public void setMaxRequestBytes(int maxRequestBytes) {
        this.maxRequestBytes = maxRequestBytes <= 0 ? DEFAULT_MAX_REQUEST_BYTES : maxRequestBytes;
    }

    public List<PartnerDefinition> partners() {
        return partners;
    }

    public void setPartners(List<PartnerDefinition> partners) {
        this.partners = partners == null ? List.of() : List.copyOf(partners);
    }

    public Resilience resilience() {
        return resilience;
    }

    public void setResilience(Resilience resilience) {
        this.resilience = resilience == null ? new Resilience() : resilience;
    }

    public Lambda lambda() {
        return lambda;
    }

    public void setLambda(Lambda lambda) {
        this.lambda = lambda == null ? new Lambda() : lambda;
    }

    /**
     * Service credential used by the M8 Lambda callback bridge when calling MS
     * internal callback endpoints (ADR-0003). Verification is fail-closed: a
     * missing key id or secret rejects internal calls.
     */
    public static class Lambda {

        private String keyId = "";
        private String secret = "";

        public String keyId() {
            return keyId;
        }

        public void setKeyId(String keyId) {
            this.keyId = keyId == null ? "" : keyId.trim();
        }

        public String secret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret == null ? "" : secret.trim();
        }

        @Override
        public String toString() {
            return "Lambda[keyId=" + keyId + ", secret=" + (secret == null || secret.isBlank() ? "" : "***") + "]";
        }
    }

    /**
     * Outbound resilience settings (M5). Non-positive values fall back to safe
     * defaults so an empty properties block still yields a working client.
     */
    public static class Resilience {

        private int maxRetries = 2;
        private long initialBackoffMs = 100;
        private double backoffMultiplier = 2.0;
        private long maxBackoffMs = 1000;
        private int circuitFailureThreshold = 5;
        private long circuitOpenDurationSeconds = 30;
        private int halfOpenMaxCalls = 1;
        private int bulkheadMaxConcurrent = 10;
        private int idempotencyExpirationDays = 30;
        private long retryJitterMs = 50;

        public Resilience() {
        }

        public Resilience(int maxRetries, long initialBackoffMs, double backoffMultiplier,
                          long maxBackoffMs, int circuitFailureThreshold,
                          long circuitOpenDurationSeconds, int halfOpenMaxCalls,
                          int bulkheadMaxConcurrent, int idempotencyExpirationDays,
                          long retryJitterMs) {
            this.maxRetries = maxRetries;
            this.initialBackoffMs = initialBackoffMs;
            this.backoffMultiplier = backoffMultiplier;
            this.maxBackoffMs = maxBackoffMs;
            this.circuitFailureThreshold = circuitFailureThreshold;
            this.circuitOpenDurationSeconds = circuitOpenDurationSeconds;
            this.halfOpenMaxCalls = halfOpenMaxCalls;
            this.bulkheadMaxConcurrent = bulkheadMaxConcurrent;
            this.idempotencyExpirationDays = idempotencyExpirationDays;
            this.retryJitterMs = retryJitterMs;
            normalize();
        }

        public int maxRetries() {
            return maxRetries;
        }

        public void setMaxRetries(int maxRetries) {
            this.maxRetries = maxRetries;
            normalize();
        }

        public long initialBackoffMs() {
            return initialBackoffMs;
        }

        public void setInitialBackoffMs(long initialBackoffMs) {
            this.initialBackoffMs = initialBackoffMs;
            normalize();
        }

        public double backoffMultiplier() {
            return backoffMultiplier;
        }

        public void setBackoffMultiplier(double backoffMultiplier) {
            this.backoffMultiplier = backoffMultiplier;
            normalize();
        }

        public long maxBackoffMs() {
            return maxBackoffMs;
        }

        public void setMaxBackoffMs(long maxBackoffMs) {
            this.maxBackoffMs = maxBackoffMs;
            normalize();
        }

        public int circuitFailureThreshold() {
            return circuitFailureThreshold;
        }

        public void setCircuitFailureThreshold(int circuitFailureThreshold) {
            this.circuitFailureThreshold = circuitFailureThreshold;
            normalize();
        }

        public long circuitOpenDurationSeconds() {
            return circuitOpenDurationSeconds;
        }

        public void setCircuitOpenDurationSeconds(long circuitOpenDurationSeconds) {
            this.circuitOpenDurationSeconds = circuitOpenDurationSeconds;
            normalize();
        }

        public int halfOpenMaxCalls() {
            return halfOpenMaxCalls;
        }

        public void setHalfOpenMaxCalls(int halfOpenMaxCalls) {
            this.halfOpenMaxCalls = halfOpenMaxCalls;
            normalize();
        }

        public int bulkheadMaxConcurrent() {
            return bulkheadMaxConcurrent;
        }

        public void setBulkheadMaxConcurrent(int bulkheadMaxConcurrent) {
            this.bulkheadMaxConcurrent = bulkheadMaxConcurrent;
            normalize();
        }

        public int idempotencyExpirationDays() {
            return idempotencyExpirationDays;
        }

        public void setIdempotencyExpirationDays(int idempotencyExpirationDays) {
            this.idempotencyExpirationDays = idempotencyExpirationDays;
            normalize();
        }

        public long retryJitterMs() {
            return retryJitterMs;
        }

        public void setRetryJitterMs(long retryJitterMs) {
            this.retryJitterMs = retryJitterMs;
            normalize();
        }

        private void normalize() {
            if (maxRetries <= 0) {
                maxRetries = 2;
            }
            if (initialBackoffMs <= 0) {
                initialBackoffMs = 100;
            }
            if (backoffMultiplier <= 1.0) {
                backoffMultiplier = 2.0;
            }
            if (maxBackoffMs <= 0) {
                maxBackoffMs = 1000;
            }
            if (circuitFailureThreshold <= 0) {
                circuitFailureThreshold = 5;
            }
            if (circuitOpenDurationSeconds <= 0) {
                circuitOpenDurationSeconds = 30;
            }
            if (halfOpenMaxCalls <= 0) {
                halfOpenMaxCalls = 1;
            }
            if (bulkheadMaxConcurrent <= 0) {
                bulkheadMaxConcurrent = 10;
            }
            if (idempotencyExpirationDays <= 0) {
                idempotencyExpirationDays = 30;
            }
            if (retryJitterMs < 0) {
                retryJitterMs = 50;
            }
        }

        @Override
        public String toString() {
            return "Resilience[" +
                    "maxRetries=" + maxRetries +
                    ", initialBackoffMs=" + initialBackoffMs +
                    ", backoffMultiplier=" + backoffMultiplier +
                    ", maxBackoffMs=" + maxBackoffMs +
                    ", circuitFailureThreshold=" + circuitFailureThreshold +
                    ", circuitOpenDurationSeconds=" + circuitOpenDurationSeconds +
                    ", halfOpenMaxCalls=" + halfOpenMaxCalls +
                    ", bulkheadMaxConcurrent=" + bulkheadMaxConcurrent +
                    ", idempotencyExpirationDays=" + idempotencyExpirationDays +
                    ", retryJitterMs=" + retryJitterMs +
                    ']';
        }
    }

    public static class PartnerDefinition {

        private String code;
        private String name;
        private boolean enabled;
        private String baseUrl;
        private int connectTimeoutMs = 2000;
        private int readTimeoutMs = 5000;
        private int callbackTimeoutSeconds = 1800;
        private String schemaVersion = "1.0";
        private PartnerAuthType authType = PartnerAuthType.HMAC_SHA256;
        private String activeKeyId;
        private String nextKeyId;
        private String activeKeySecret;
        private String nextKeySecret;

        public PartnerDefinition() {
        }

        public PartnerDefinition(String code, String name, boolean enabled, String baseUrl,
                                 int connectTimeoutMs, int readTimeoutMs, int callbackTimeoutSeconds,
                                 String schemaVersion, PartnerAuthType authType,
                                 String activeKeyId, String nextKeyId,
                                 String activeKeySecret, String nextKeySecret) {
            this.code = code;
            this.name = name;
            this.enabled = enabled;
            this.baseUrl = baseUrl;
            this.connectTimeoutMs = connectTimeoutMs;
            this.readTimeoutMs = readTimeoutMs;
            this.callbackTimeoutSeconds = callbackTimeoutSeconds;
            this.schemaVersion = schemaVersion;
            this.authType = authType;
            this.activeKeyId = activeKeyId;
            this.nextKeyId = nextKeyId;
            this.activeKeySecret = activeKeySecret;
            this.nextKeySecret = nextKeySecret;
            normalize();
        }

        public String code() {
            return code;
        }

        public void setCode(String code) {
            this.code = code;
        }

        public String name() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public boolean enabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String baseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public int connectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs <= 0 ? 2000 : connectTimeoutMs;
        }

        public int readTimeoutMs() {
            return readTimeoutMs;
        }

        public void setReadTimeoutMs(int readTimeoutMs) {
            this.readTimeoutMs = readTimeoutMs <= 0 ? 5000 : readTimeoutMs;
        }

        public int callbackTimeoutSeconds() {
            return callbackTimeoutSeconds;
        }

        public void setCallbackTimeoutSeconds(int callbackTimeoutSeconds) {
            this.callbackTimeoutSeconds = callbackTimeoutSeconds <= 0 ? 1800 : callbackTimeoutSeconds;
        }

        public String schemaVersion() {
            return schemaVersion;
        }

        public void setSchemaVersion(String schemaVersion) {
            this.schemaVersion = schemaVersion == null || schemaVersion.isBlank() ? "1.0" : schemaVersion;
        }

        public PartnerAuthType authType() {
            return authType;
        }

        public void setAuthType(PartnerAuthType authType) {
            this.authType = authType == null ? PartnerAuthType.HMAC_SHA256 : authType;
        }

        public String activeKeyId() {
            return activeKeyId;
        }

        public void setActiveKeyId(String activeKeyId) {
            this.activeKeyId = activeKeyId;
        }

        public String nextKeyId() {
            return nextKeyId;
        }

        public void setNextKeyId(String nextKeyId) {
            this.nextKeyId = nextKeyId == null || nextKeyId.isBlank() ? null : nextKeyId.trim();
        }

        public String activeKeySecret() {
            return activeKeySecret;
        }

        public void setActiveKeySecret(String activeKeySecret) {
            this.activeKeySecret = activeKeySecret == null || activeKeySecret.isBlank()
                    ? null : activeKeySecret;
        }

        public String nextKeySecret() {
            return nextKeySecret;
        }

        public void setNextKeySecret(String nextKeySecret) {
            this.nextKeySecret = nextKeySecret == null || nextKeySecret.isBlank()
                    ? null : nextKeySecret;
        }

        private void normalize() {
            if (connectTimeoutMs <= 0) {
                connectTimeoutMs = 2000;
            }
            if (readTimeoutMs <= 0) {
                readTimeoutMs = 5000;
            }
            if (callbackTimeoutSeconds <= 0) {
                callbackTimeoutSeconds = 1800;
            }
            if (schemaVersion == null || schemaVersion.isBlank()) {
                schemaVersion = "1.0";
            }
            if (authType == null) {
                authType = PartnerAuthType.HMAC_SHA256;
            }
            if (nextKeyId != null && nextKeyId.isBlank()) {
                nextKeyId = null;
            }
            if (activeKeySecret != null && activeKeySecret.isBlank()) {
                activeKeySecret = null;
            }
            if (nextKeySecret != null && nextKeySecret.isBlank()) {
                nextKeySecret = null;
            }
        }

        @Override
        public String toString() {
            return "PartnerDefinition[" +
                    "code=" + code +
                    ", name=" + name +
                    ", enabled=" + enabled +
                    ", baseUrl=" + baseUrl +
                    ", connectTimeoutMs=" + connectTimeoutMs +
                    ", readTimeoutMs=" + readTimeoutMs +
                    ", callbackTimeoutSeconds=" + callbackTimeoutSeconds +
                    ", schemaVersion=" + schemaVersion +
                    ", authType=" + authType +
                    ", activeKeyId=" + activeKeyId +
                    ", nextKeyId=" + nextKeyId +
                    ", activeKeySecret=" + (activeKeySecret == null ? "<unset>" : "***") +
                    ", nextKeySecret=" + (nextKeySecret == null ? "<unset>" : "***") +
                    ']';
        }
    }

    @Override
    public String toString() {
        return "IntegrationProperties[" +
                "enabled=" + enabled +
                ", maxRequestBytes=" + maxRequestBytes +
                ", partners=" + partners +
                ", resilience=" + resilience +
                ", lambda=" + lambda +
                ']';
    }
}
