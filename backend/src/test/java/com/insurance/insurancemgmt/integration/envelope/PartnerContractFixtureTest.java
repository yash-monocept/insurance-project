package com.insurance.insurancemgmt.integration.envelope;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * Runs every fixture from the M0 contract manifest through the Java validator
 * and asserts the manifest's expected outcome and stable business error code.
 */
class PartnerContractFixtureTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final EnvelopeValidator validator = new EnvelopeValidator();
    private final ObjectMapper wireMapper = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    static Path contractsRoot() {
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

    @Test
    void everyContractFixtureMatchesItsExpectedOutcomeAndErrorCode() throws Exception {
        Path root = contractsRoot();
        JsonNode manifest = mapper.readTree(Files.readString(root.resolve("fixtures/manifest.json")));
        Path fixtureRoot = root.resolve("fixtures");

        int checked = 0;
        int valid = 0;
        int invalid = 0;
        for (JsonNode entry : manifest.get("fixtures")) {
            String file = entry.get("file").asText();
            String schema = entry.get("schema").asText();
            boolean expectedValid = entry.get("valid").asBoolean();
            String expectedCode = entry.get("errorCode").isNull()
                    ? null : entry.get("errorCode").asText();
            JsonNode fixture = mapper.readTree(Files.readString(fixtureRoot.resolve(file).toAbsolutePath()
                    .normalize()));
            checked++;

            if ("error-response".equals(schema)) {
                JsonNode error = fixture.get("error");
                String code = error.get("code").asText();
                if (expectedValid) {
                    valid++;
                    assertThat(IntegrationErrorCode.fromWire(code)).isPresent();
                    IntegrationErrorCode resolved = IntegrationErrorCode.fromWireOrInternal(code);
                    assertThat(resolved.name()).isEqualTo(code);
                    assertThat(error.get("retryable").asBoolean()).isEqualTo(resolved.retryable());
                } else {
                    invalid++;
                    assertThat(IntegrationErrorCode.fromWire(code)).isEmpty();
                    assertThat(IntegrationErrorCode.fromWireOrInternal(code).name()).isEqualTo(expectedCode);
                }
                continue;
            }

            if (expectedValid) {
                valid++;
                IntegrationEnvelope envelope = validator.validate(fixture);
                assertThat(envelope.header().messageType()).isEqualTo(fixture.at("/header/messageType").asText());
                if ("claim-survey-request".equals(schema)) {
                    assertThat(envelope.request().payload()).isInstanceOf(ClaimSurveyRequestPayload.class);
                } else if ("claim-survey-result".equals(schema)) {
                    assertThat(envelope.request().payload()).isInstanceOf(ClaimSurveyResultPayload.class);
                }

                // The typed records must serialize back into a contract-valid body.
                String serialized = wireMapper.writeValueAsString(envelope);
                IntegrationEnvelope roundTripped = validator.validate(serialized);
                assertThat(roundTripped).isEqualTo(envelope);
            } else {
                invalid++;
                Throwable thrown = catchThrowable(() -> validator.validate(fixture));
                assertThat(thrown)
                        .as("fixture %s should be rejected with %s", file, expectedCode)
                        .isInstanceOf(IntegrationException.class);
                IntegrationException exception = (IntegrationException) thrown;
                assertThat(exception.getCode().name())
                        .as("fixture %s", file)
                        .isEqualTo(expectedCode);
                assertThat(exception.getDetails()).isNotEmpty();
                assertThat(exception.getMessage()).isNotBlank();
            }
        }

        assertThat(checked).isEqualTo(17);
        assertThat(valid).isEqualTo(4);
        assertThat(invalid).isEqualTo(13);
    }

    @Test
    void errorResponseSchemaEnumMatchesTheJavaErrorCodeCatalog() throws Exception {
        String schema = Files.readString(contractsRoot().resolve("schemas/error-response.v1.schema.json"));
        JsonNode codesNode = mapper.readTree(schema).at("/properties/error/properties/code/enum");
        List<String> schemaCodes = new ArrayList<>();
        codesNode.forEach(node -> schemaCodes.add(node.asText()));

        List<String> javaCodes = new ArrayList<>();
        for (IntegrationErrorCode code : IntegrationErrorCode.values()) {
            javaCodes.add(code.name());
        }

        assertThat(javaCodes).containsExactlyInAnyOrderElementsOf(schemaCodes);

        List<String> retryable = new ArrayList<>();
        for (IntegrationErrorCode code : IntegrationErrorCode.values()) {
            if (code.retryable()) {
                retryable.add(code.name());
            }
        }
        assertThat(retryable).containsExactlyInAnyOrder(
                "PARTNER_UNAVAILABLE", "PROCESSING_FAILED", "INTERNAL_ERROR");
    }

    @Test
    void serializationOfValidFixturesMatchesSchemaShape() throws Exception {
        Path root = contractsRoot();
        for (String file : List.of(
                "fixtures/valid/claim-survey-request.valid.json",
                "fixtures/valid/claim-survey-result.valid.json",
                "fixtures/valid/claim-survey-result-failed.valid.json")) {
            ObjectNode original = (ObjectNode) mapper.readTree(Files.readString(root.resolve(file)));
            IntegrationEnvelope envelope = validator.validate(original);
            ObjectNode serialized = (ObjectNode) wireMapper.readTree(wireMapper.writeValueAsString(envelope));
            assertThat(serialized.at("/header/messageId").asText())
                    .isEqualTo(original.at("/header/messageId").asText());
            assertThat(serialized.at("/header/correlationId").asText())
                    .isEqualTo(original.at("/header/correlationId").asText());
            assertThat(serialized.at("/request/metadata/company").asText())
                    .isEqualTo(original.at("/request/metadata/company").asText());
            assertThat(validator.validate(serialized)).isEqualTo(envelope);
        }
    }
}
