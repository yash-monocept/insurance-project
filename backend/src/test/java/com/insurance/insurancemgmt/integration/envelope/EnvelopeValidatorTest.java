package com.insurance.insurancemgmt.integration.envelope;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EnvelopeValidatorTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final EnvelopeValidator validator = new EnvelopeValidator();

    private ObjectNode validRequest() throws Exception {
        return (ObjectNode) mapper.readTree(Files.readString(
                PartnerContractFixtureTest.contractsRoot()
                        .resolve("fixtures/valid/claim-survey-request.valid.json")));
    }

    private ObjectNode validResult() throws Exception {
        return (ObjectNode) mapper.readTree(Files.readString(
                PartnerContractFixtureTest.contractsRoot()
                        .resolve("fixtures/valid/claim-survey-result.valid.json")));
    }

    @Test
    void parsesTheReferenceRequestIntoTypedRecords() throws Exception {
        IntegrationEnvelope envelope = validator.validate(validRequest());

        assertThat(envelope.header().messageId()).isEqualTo(UUID.fromString("1b2c3d4e-5f60-4a71-8b82-93a4b5c6d7e8"));
        assertThat(envelope.header().correlationId()).isEqualTo(UUID.fromString("6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d"));
        assertThat(envelope.header().causationId()).isNull();
        assertThat(envelope.header().timestamp()).isEqualTo(Instant.parse("2026-12-30T10:15:30Z"));
        assertThat(envelope.request().metadata().actor().role()).isEqualTo("CUSTOMER");
        ClaimSurveyRequestPayload payload = (ClaimSurveyRequestPayload) envelope.request().payload();
        assertThat(payload.claimNumber()).isEqualTo("CLM-2026-000123");
        assertThat(payload.claimAmount()).isEqualTo(new Money("85000.00", "INR"));
        assertThat(payload.vehicle().manufactureYear()).isEqualTo(2022);
    }

    @Test
    void parsesTheReferenceResultIntoTypedRecords() throws Exception {
        IntegrationEnvelope envelope = validator.validate(validResult());

        ClaimSurveyResultPayload payload = (ClaimSurveyResultPayload) envelope.request().payload();
        assertThat(envelope.header().causationId()).isNotNull();
        assertThat(payload.surveyStatus()).isEqualTo(ClaimSurveyResultPayload.SurveyStatus.COMPLETED);
        assertThat(payload.assessment().recommendation())
                .isEqualTo(ClaimSurveyResultPayload.Recommendation.PARTIAL);
        assertThat(payload.assessment().estimatedRepairCost()).isEqualTo(new Money("62000.00", "INR"));
    }

    @Test
    void rejectsMalformedJsonAndMissingHeaderAsInvalidEnvelope() {
        assertCode(() -> validator.validate("{not json"), IntegrationErrorCode.INVALID_ENVELOPE);
        assertCode(() -> validator.validate((JsonNode) null), IntegrationErrorCode.INVALID_ENVELOPE);
        assertCode(() -> validator.validate("{}"), IntegrationErrorCode.INVALID_ENVELOPE);
    }

    @Test
    void rejectsUnknownFieldsAtEnvelopeAndPayloadLevels() throws Exception {
        ObjectNode request = validRequest();
        ((ObjectNode) request.get("header")).put("signature", "v1=deadbeef");
        assertCode(() -> validator.validate(request), IntegrationErrorCode.INVALID_ENVELOPE);

        ObjectNode result = validResult();
        ((ObjectNode) result.get("request").get("payload").get("assessment")).put("bonus", true);
        assertCode(() -> validator.validate(result), IntegrationErrorCode.PAYLOAD_INVALID);
    }

    @Test
    void enforcesMessageSpecificHeaderAndMetadataConstraints() throws Exception {
        ObjectNode wrongSource = validRequest();
        ((ObjectNode) wrongSource.get("header")).put("source", "XBANK");
        assertCode(() -> validator.validate(wrongSource), IntegrationErrorCode.INVALID_ENVELOPE);

        ObjectNode wrongChannel = validRequest();
        ((ObjectNode) wrongChannel.at("/request/metadata")).put("source", "XBANK_CALLBACK");
        assertCode(() -> validator.validate(wrongChannel), IntegrationErrorCode.INVALID_ENVELOPE);

        ObjectNode wrongActor = validResult();
        ((ObjectNode) wrongActor.at("/request/metadata/actor")).put("id", "SOMEONE_ELSE");
        assertCode(() -> validator.validate(wrongActor), IntegrationErrorCode.INVALID_ENVELOPE);
    }

    @Test
    void enforcesConditionalRulesOnSurveyResultPayload() throws Exception {
        ObjectNode failedWithAssessment = validResult();
        ((ObjectNode) failedWithAssessment.at("/request/payload")).put("surveyStatus", "FAILED");
        assertCode(() -> validator.validate(failedWithAssessment), IntegrationErrorCode.PAYLOAD_INVALID);

        ObjectNode completedWithoutSurveyor = validResult();
        ((ObjectNode) completedWithoutSurveyor.at("/request/payload")).remove("surveyor");
        assertCode(() -> validator.validate(completedWithoutSurveyor), IntegrationErrorCode.PAYLOAD_INVALID);

        ObjectNode failed = (ObjectNode) mapper.readTree(Files.readString(
                PartnerContractFixtureTest.contractsRoot()
                        .resolve("fixtures/valid/claim-survey-result-failed.valid.json")));
        IntegrationEnvelope envelope = validator.validate(failed);
        ClaimSurveyResultPayload payload = (ClaimSurveyResultPayload) envelope.request().payload();
        assertThat(payload.surveyStatus()).isEqualTo(ClaimSurveyResultPayload.SurveyStatus.FAILED);
        assertThat(payload.failureReason()).isNotBlank();
    }

    @Test
    void rejectsWrongJsonTypesForMoneyAndVehicleYear() throws Exception {
        ObjectNode amountAsNumber = validRequest();
        ((ObjectNode) amountAsNumber.at("/request/payload/claimAmount")).put("amount", 85000);
        assertCode(() -> validator.validate(amountAsNumber), IntegrationErrorCode.PAYLOAD_INVALID);

        ObjectNode decimalYear = validRequest();
        ((ObjectNode) decimalYear.at("/request/payload/vehicle")).put("manufactureYear", 2022.5);
        assertCode(() -> validator.validate(decimalYear), IntegrationErrorCode.PAYLOAD_INVALID);

        ObjectNode badDate = validRequest();
        ((ObjectNode) badDate.at("/request/payload")).put("incidentDate", "2026-13-40");
        assertCode(() -> validator.validate(badDate), IntegrationErrorCode.PAYLOAD_INVALID);
    }

    @Test
    void beanValidationIsActiveForDirectlyConstructedEnvelopes() throws Exception {
        IntegrationEnvelope valid = validator.validate(validRequest());
        EnvelopeHeader invalidHeader = new EnvelopeHeader(
                valid.header().messageId(),
                valid.header().correlationId(),
                valid.header().causationId(),
                valid.header().messageType(),
                valid.header().schemaVersion(),
                valid.header().timestamp(),
                valid.header().source(),
                valid.header().target(),
                "short");
        IntegrationEnvelope invalid = new IntegrationEnvelope(invalidHeader, valid.request());

        assertThatThrownBy(() -> validator.validateBeanConstraints(invalid))
                .isInstanceOfSatisfying(IntegrationException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(IntegrationErrorCode.INVALID_ENVELOPE);
                    assertThat(ex.getDetails().get(0).field()).isEqualTo("header.idempotencyKey");
                });
    }

    @Test
    void messageTypeRegistryDistinguishesUnknownTypeFromUnsupportedVersion() {
        MessageTypeRegistry registry = new MessageTypeRegistry();

        assertThat(registry.find("CLAIM.SURVEY.REQUEST"))
                .contains(IntegrationMessageType.CLAIM_SURVEY_REQUEST);
        assertThat(registry.all())
                .containsExactlyInAnyOrder(IntegrationMessageType.values());
        MessageTypeRegistry subset = new MessageTypeRegistry(
                List.of(IntegrationMessageType.CLAIM_SURVEY_REQUEST));
        assertThat(subset.all()).containsExactly(IntegrationMessageType.CLAIM_SURVEY_REQUEST);
        assertThat(registry.find("NOPE")).isEmpty();
        assertThat(registry.require("CLAIM.SURVEY.REQUEST", "1.0"))
                .isEqualTo(IntegrationMessageType.CLAIM_SURVEY_REQUEST);

        assertThatThrownBy(() -> registry.require("CLAIM.UNKNOWN.EVENT", "1.0"))
                .isInstanceOfSatisfying(IntegrationException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(IntegrationErrorCode.UNKNOWN_MESSAGE_TYPE));
        assertThatThrownBy(() -> registry.require("CLAIM.SURVEY.REQUEST", "2.0"))
                .isInstanceOfSatisfying(IntegrationException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(IntegrationErrorCode.UNSUPPORTED_SCHEMA_VERSION));
    }

    @Test
    void buildsTheContractErrorResponseWithRetryabilityAndDetails() {
        IntegrationException exception = new IntegrationException(
                IntegrationErrorCode.PAYLOAD_INVALID,
                "Payload failed validation",
                "6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d",
                List.of(new IntegrationErrorDetail("request.payload.claimNumber", "is required")));
        IntegrationErrorResponse response = IntegrationErrorResponse.from(exception, Instant.parse("2026-12-30T10:15:30Z"));

        assertThat(response.success()).isFalse();
        assertThat(response.error().code()).isEqualTo(IntegrationErrorCode.PAYLOAD_INVALID);
        assertThat(response.error().retryable()).isFalse();
        assertThat(response.error().correlationId()).isEqualTo("6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d");
        assertThat(response.error().details()).containsExactly(
                new IntegrationErrorDetail("request.payload.claimNumber", "is required"));
        assertThat(response.timestamp()).isEqualTo(Instant.parse("2026-12-30T10:15:30Z"));
    }

    private void assertCode(ThrowingCall call, IntegrationErrorCode expected) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(IntegrationException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(expected));
    }

    @FunctionalInterface
    private interface ThrowingCall {
        void run() throws Exception;
    }
}
