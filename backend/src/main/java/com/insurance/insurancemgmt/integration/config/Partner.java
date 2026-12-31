package com.insurance.insurancemgmt.integration.config;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;

/**
 * A registered external partner and its integration settings (M2).
 *
 * <p>Secrets are deliberately not stored on this entity. The configured key
 * ids live here (and select the signing key), while the key material is read
 * from configuration/secret storage by {@link PartnerRegistry}.</p>
 */
@Entity
@Table(name = "partner", uniqueConstraints = @UniqueConstraint(columnNames = "code"))
public class Partner {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotNull
    @Pattern(regexp = "^[A-Z0-9_]{2,40}$")
    @Column(name = "code", nullable = false, unique = true, length = 40)
    private String code;

    @NotNull
    @Size(min = 1, max = 120)
    @Column(name = "name", nullable = false, length = 120)
    private String name;

    @NotNull
    @Column(name = "enabled", nullable = false)
    private Boolean enabled = true;

    @NotNull
    @Pattern(regexp = "^https?://[^\\s]+$")
    @Size(max = 500)
    @Column(name = "base_url", nullable = false, length = 500)
    private String baseUrl;

    @NotNull
    @Min(100)
    @Column(name = "connect_timeout_ms", nullable = false)
    private Integer connectTimeoutMs = 2000;

    @NotNull
    @Min(100)
    @Column(name = "read_timeout_ms", nullable = false)
    private Integer readTimeoutMs = 5000;

    @NotNull
    @Min(1)
    @Column(name = "callback_timeout_seconds", nullable = false)
    private Integer callbackTimeoutSeconds = 1800;

    @NotNull
    @Pattern(regexp = "^(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)$")
    @Column(name = "schema_version", nullable = false, length = 20)
    private String schemaVersion = "1.0";

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "auth_type", nullable = false, length = 30)
    private PartnerAuthType authType = PartnerAuthType.HMAC_SHA256;

    @NotNull
    @Size(min = 1, max = 80)
    @Column(name = "active_key_id", nullable = false, length = 80)
    private String activeKeyId;

    @Size(max = 80)
    @Column(name = "next_key_id", length = 80)
    private String nextKeyId;

    @Column(name = "created_date", nullable = false, updatable = false)
    private LocalDateTime createdDate;

    @Column(name = "updated_date")
    private LocalDateTime updatedDate;

    public Partner() {
    }

    public Partner(Long id, String code, String name, Boolean enabled, String baseUrl,
                   Integer connectTimeoutMs, Integer readTimeoutMs, Integer callbackTimeoutSeconds,
                   String schemaVersion, PartnerAuthType authType,
                   String activeKeyId, String nextKeyId,
                   LocalDateTime createdDate, LocalDateTime updatedDate) {
        this.id = id;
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
        this.createdDate = createdDate;
        this.updatedDate = updatedDate;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public Boolean getEnabled() { return enabled; }
    public void setEnabled(Boolean enabled) { this.enabled = enabled; }
    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    public Integer getConnectTimeoutMs() { return connectTimeoutMs; }
    public void setConnectTimeoutMs(Integer connectTimeoutMs) { this.connectTimeoutMs = connectTimeoutMs; }
    public Integer getReadTimeoutMs() { return readTimeoutMs; }
    public void setReadTimeoutMs(Integer readTimeoutMs) { this.readTimeoutMs = readTimeoutMs; }
    public Integer getCallbackTimeoutSeconds() { return callbackTimeoutSeconds; }
    public void setCallbackTimeoutSeconds(Integer callbackTimeoutSeconds) { this.callbackTimeoutSeconds = callbackTimeoutSeconds; }
    public String getSchemaVersion() { return schemaVersion; }
    public void setSchemaVersion(String schemaVersion) { this.schemaVersion = schemaVersion; }
    public PartnerAuthType getAuthType() { return authType; }
    public void setAuthType(PartnerAuthType authType) { this.authType = authType; }
    public String getActiveKeyId() { return activeKeyId; }
    public void setActiveKeyId(String activeKeyId) { this.activeKeyId = activeKeyId; }
    public String getNextKeyId() { return nextKeyId; }
    public void setNextKeyId(String nextKeyId) { this.nextKeyId = nextKeyId; }
    public LocalDateTime getCreatedDate() { return createdDate; }
    public void setCreatedDate(LocalDateTime createdDate) { this.createdDate = createdDate; }
    public LocalDateTime getUpdatedDate() { return updatedDate; }
    public void setUpdatedDate(LocalDateTime updatedDate) { this.updatedDate = updatedDate; }

    @PrePersist
    protected void onCreate() {
        createdDate = LocalDateTime.now();
        updatedDate = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedDate = LocalDateTime.now();
    }
}
