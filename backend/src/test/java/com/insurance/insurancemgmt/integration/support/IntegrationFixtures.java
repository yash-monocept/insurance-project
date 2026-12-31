package com.insurance.insurancemgmt.integration.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Locates and loads the committed contract fixtures for integration tests.
 */
public final class IntegrationFixtures {

    private IntegrationFixtures() {
    }

    public static Path contractsRoot() {
        Path current = Path.of("").toAbsolutePath();
        for (int depth = 0; depth < 8 && current != null; depth++, current = current.getParent()) {
            Path candidate = current.resolve("docs/contracts/partner-integration");
            if (Files.isRegularFile(candidate.resolve("fixtures/manifest.json"))) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not find docs/contracts/partner-integration from "
                + Path.of("").toAbsolutePath());
    }

    public static ObjectNode validResult(ObjectMapper mapper) throws IOException {
        return readObject(mapper, "fixtures/valid/claim-survey-result.valid.json");
    }

    public static ObjectNode validRequest(ObjectMapper mapper) throws IOException {
        return readObject(mapper, "fixtures/valid/claim-survey-request.valid.json");
    }

    private static ObjectNode readObject(ObjectMapper mapper, String relative) throws IOException {
        JsonNode node = mapper.readTree(Files.readString(contractsRoot().resolve(relative)));
        if (!(node instanceof ObjectNode objectNode)) {
            throw new IllegalStateException("Fixture is not a JSON object: " + relative);
        }
        return objectNode;
    }
}
