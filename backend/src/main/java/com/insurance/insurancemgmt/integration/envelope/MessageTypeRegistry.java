package com.insurance.insurancemgmt.integration.envelope;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Resolves wire {@code messageType} names to registered
 * {@link IntegrationMessageType} definitions and checks schema versions.
 */
public class MessageTypeRegistry {

    private final Map<String, IntegrationMessageType> byWireName;
    private final List<IntegrationMessageType> allTypes;

    public MessageTypeRegistry() {
        this(List.of(IntegrationMessageType.values()));
    }

    public MessageTypeRegistry(List<IntegrationMessageType> types) {
        this.byWireName = Collections.unmodifiableMap(types.stream()
                .collect(Collectors.toMap(IntegrationMessageType::wireName, Function.identity(),
                        (first, second) -> {
                            throw new IllegalStateException(
                                    "Duplicate integration message type: " + first.wireName());
                        }, LinkedHashMap::new)));
        this.allTypes = List.copyOf(byWireName.values());
    }

    public Optional<IntegrationMessageType> find(String messageType) {
        return Optional.ofNullable(byWireName.get(messageType));
    }

    public List<IntegrationMessageType> all() {
        return allTypes;
    }

    public IntegrationMessageType require(String messageType) {
        return find(messageType)
                .orElseThrow(() -> new IntegrationException(
                        IntegrationErrorCode.UNKNOWN_MESSAGE_TYPE,
                        "Unknown message type: " + messageType,
                        null,
                        List.of(new IntegrationErrorDetail("header.messageType",
                                "is not a registered message type"))));
    }

    public IntegrationMessageType require(String messageType, String schemaVersion) {
        IntegrationMessageType type = require(messageType);
        if (!type.supportsVersion(schemaVersion)) {
            throw new IntegrationException(
                    IntegrationErrorCode.UNSUPPORTED_SCHEMA_VERSION,
                    "Unsupported schemaVersion " + schemaVersion + " for " + messageType,
                    null,
                    List.of(new IntegrationErrorDetail("header.schemaVersion",
                            "supported versions: " + type.supportedVersions())));
        }
        return type;
    }
}
