package com.insurance.insurancemgmt.integration.envelope;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Validates a raw partner integration envelope against the v1 contract.
 *
 * <p>The JSON Schemas in {@code docs/contracts/partner-integration/schemas/} are
 * the cross-language source of truth. This class mirrors their rules and maps a
 * failure to the stable {@link IntegrationErrorCode} taxonomy:</p>
 * <ul>
 *   <li>envelope/header/metadata structure and message-level constants →
 *       {@code INVALID_ENVELOPE};</li>
 *   <li>unregistered message type → {@code UNKNOWN_MESSAGE_TYPE};</li>
 *   <li>registered type with unsupported version →
 *       {@code UNSUPPORTED_SCHEMA_VERSION};</li>
 *   <li>payload schema/conditional rules → {@code PAYLOAD_INVALID}.</li>
 * </ul>
 *
 * <p>Validation stops at the first failing layer. After the JSON tree checks,
 * the typed records are constructed and validated once more with Bean
 * Validation, so annotations on the records are active for both parsed and
 * directly constructed envelopes.</p>
 */
public class EnvelopeValidator {

    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");
    private static final Pattern MESSAGE_TYPE_PATTERN = Pattern.compile(
            "^[A-Z][A-Z0-9_]*(\\.[A-Z0-9_]+)+$");
    private static final Pattern SCHEMA_VERSION_PATTERN = Pattern.compile(
            "^(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)$");
    private static final Pattern TIMESTAMP_PATTERN = Pattern.compile(
            "^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,3})?Z$");
    private static final Pattern SOURCE_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{1,39}$");
    private static final Pattern IDEMPOTENCY_KEY_PATTERN = Pattern.compile("^[A-Za-z0-9._:-]+$");
    private static final Pattern COMPANY_PATTERN = Pattern.compile("^[A-Z0-9_]{2,40}$");
    private static final Pattern CLAIM_NUMBER_PATTERN = Pattern.compile("^CLM-[A-Za-z0-9-]{1,40}$");
    private static final Pattern POLICY_NUMBER_PATTERN = Pattern.compile("^POL-[A-Za-z0-9-]{1,40}$");
    private static final Pattern DATE_PATTERN = Pattern.compile("^[0-9]{4}-[0-9]{2}-[0-9]{2}$");
    private static final Pattern REGISTRATION_PATTERN = Pattern.compile("^[A-Z0-9-]{4,20}$");
    private static final Pattern MOBILE_PATTERN = Pattern.compile("^\\+?[0-9]{7,15}$");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern AMOUNT_PATTERN = Pattern.compile("^(0|[1-9][0-9]{0,11})\\.[0-9]{2}$");
    private static final Pattern CURRENCY_PATTERN = Pattern.compile("^[A-Z]{3}$");

    private static final Set<String> ROOT_REQUIRED = Set.of("header", "request");
    private static final Set<String> HEADER_REQUIRED = Set.of(
            "messageId", "correlationId", "messageType", "schemaVersion",
            "timestamp", "source", "target", "idempotencyKey");
    private static final Set<String> HEADER_OPTIONAL = Set.of("causationId");
    private static final Set<String> REQUEST_REQUIRED = Set.of("metadata", "payload");
    private static final Set<String> METADATA_REQUIRED = Set.of("source", "company", "actor");
    private static final Set<String> ACTOR_REQUIRED = Set.of("type", "id");
    private static final Set<String> ACTOR_OPTIONAL = Set.of("role");
    private static final Set<String> REQUEST_SOURCE_CHANNELS = Set.of(
            "CUSTOMER_PORTAL", "AGENT_PORTAL", "ADMIN_PORTAL", "INSURANCE_MS");

    private static final Set<String> SURVEY_REQUEST_REQUIRED = Set.of(
            "claimNumber", "policyNumber", "incidentDate", "surveyType", "vehicle", "claimAmount");
    private static final Set<String> SURVEY_REQUEST_OPTIONAL = Set.of("incidentLocation", "contact");
    private static final Set<String> VEHICLE_REQUIRED = Set.of("registrationNumber", "make", "model");
    private static final Set<String> VEHICLE_OPTIONAL = Set.of("manufactureYear");
    private static final Set<String> LOCATION_REQUIRED = Set.of("city");
    private static final Set<String> LOCATION_OPTIONAL = Set.of("state");
    private static final Set<String> CONTACT_FIELDS = Set.of("name", "mobile", "email");
    private static final Set<String> MONEY_REQUIRED = Set.of("amount", "currency");

    private static final Set<String> SURVEY_RESULT_REQUIRED = Set.of(
            "claimNumber", "partnerReference", "surveyStatus");
    private static final Set<String> SURVEY_RESULT_OPTIONAL = Set.of(
            "surveyedAt", "surveyor", "assessment", "remarks", "failureReason");
    private static final Set<String> SURVEYOR_REQUIRED = Set.of("name", "registrationNumber");
    private static final Set<String> ASSESSMENT_REQUIRED = Set.of(
            "repairable", "totalLoss", "estimatedRepairCost", "recommendation");

    private final ObjectMapper objectMapper;
    private final MessageTypeRegistry registry;
    private final Validator beanValidator;

    public EnvelopeValidator() {
        this(new ObjectMapper(), new MessageTypeRegistry());
    }

    public EnvelopeValidator(ObjectMapper objectMapper) {
        this(objectMapper, new MessageTypeRegistry());
    }

    EnvelopeValidator(ObjectMapper objectMapper, MessageTypeRegistry registry) {
        this.objectMapper = objectMapper;
        this.registry = registry;
        this.beanValidator = Validation.buildDefaultValidatorFactory().getValidator();
    }

    public IntegrationEnvelope validate(String rawJson) {
        if (rawJson == null) {
            throw new IntegrationException(
                    IntegrationErrorCode.INVALID_ENVELOPE,
                    "Request body is required",
                    null,
                    List.of(new IntegrationErrorDetail("$", "must be a JSON object")));
        }
        try {
            return validate(objectMapper.readTree(rawJson));
        } catch (IOException ex) {
            throw malformedJson();
        }
    }

    public IntegrationEnvelope validate(byte[] rawJson) {
        if (rawJson == null || rawJson.length == 0) {
            throw new IntegrationException(
                    IntegrationErrorCode.INVALID_ENVELOPE,
                    "Request body is required",
                    null,
                    List.of(new IntegrationErrorDetail("$", "must be a JSON object")));
        }
        try {
            return validate(objectMapper.readTree(rawJson));
        } catch (IOException ex) {
            throw malformedJson();
        }
    }

    public IntegrationEnvelope validate(JsonNode root) {
        if (root == null || !root.isObject()) {
            throw fail(IntegrationErrorCode.INVALID_ENVELOPE,
                    "Envelope must be a JSON object", null, "$", "must be a JSON object");
        }

        requireExactObject(root, "$", ROOT_REQUIRED, Set.of(), IntegrationErrorCode.INVALID_ENVELOPE, null);

        JsonNode headerNode = root.get("header");
        requireObject(headerNode, "header", IntegrationErrorCode.INVALID_ENVELOPE, null);
        String correlationId = extractCorrelationId(headerNode);

        String messageType = requireMessageType(headerNode, correlationId);
        IntegrationMessageType type = registry.find(messageType).orElseThrow(() -> fail(
                IntegrationErrorCode.UNKNOWN_MESSAGE_TYPE,
                "Unknown message type: " + messageType,
                correlationId,
                "header.messageType",
                "is not a registered message type"));
        String schemaVersion = requireSchemaVersion(headerNode, type, correlationId);

        // ---- envelope structure (header, metadata) -------------------------
        EnvelopeHeader header = parseHeader(headerNode, type, messageType, schemaVersion, correlationId);

        JsonNode requestNode = root.get("request");
        requireObject(requestNode, "request", IntegrationErrorCode.INVALID_ENVELOPE, correlationId);
        requireExactObject(requestNode, "request", REQUEST_REQUIRED, Set.of(),
                IntegrationErrorCode.INVALID_ENVELOPE, correlationId);

        JsonNode metadataNode = requestNode.get("metadata");
        requireObject(metadataNode, "request.metadata", IntegrationErrorCode.INVALID_ENVELOPE, correlationId);
        RequestMetadata metadata = parseMetadata(metadataNode, type, correlationId);

        JsonNode payloadNode = requestNode.get("payload");
        if (payloadNode == null || !payloadNode.isObject()) {
            fail(IntegrationErrorCode.INVALID_ENVELOPE,
                    "request.payload must be a JSON object", correlationId,
                    "request.payload", "must be a JSON object");
        }

        // ---- message-specific payload --------------------------------------
        IntegrationPayload payload = switch (type) {
            case CLAIM_SURVEY_REQUEST -> parseSurveyRequestPayload(payloadNode, correlationId);
            case CLAIM_SURVEY_RESULT -> parseSurveyResultPayload(payloadNode, correlationId);
        };

        IntegrationEnvelope envelope = new IntegrationEnvelope(
                header, new EnvelopeRequest(metadata, payload));
        beanValidate(envelope);
        return envelope;
    }

    /**
     * Validates an envelope that was constructed directly (for example by an
     * outbound builder) through the Bean Validation annotations on the records.
     */
    public void validateBeanConstraints(IntegrationEnvelope envelope) {
        beanValidate(envelope);
    }

    private IntegrationException malformedJson() {
        return new IntegrationException(
                IntegrationErrorCode.INVALID_ENVELOPE,
                "Request body must be valid JSON",
                null,
                List.of(new IntegrationErrorDetail("$", "malformed JSON")));
    }

    private String requireMessageType(JsonNode header, String correlationId) {
        JsonNode node = header.get("messageType");
        if (node == null || !node.isTextual()) {
            throw fail(IntegrationErrorCode.INVALID_ENVELOPE,
                    "header.messageType is required and must be a string", correlationId,
                    "header.messageType", "is required and must be a string");
        }
        String value = node.textValue();
        if (!MESSAGE_TYPE_PATTERN.matcher(value).matches()) {
            throw fail(IntegrationErrorCode.INVALID_ENVELOPE,
                    "header.messageType has an invalid format", correlationId,
                    "header.messageType", "must match " + MESSAGE_TYPE_PATTERN.pattern());
        }
        return value;
    }

    private String requireSchemaVersion(JsonNode header, IntegrationMessageType type, String correlationId) {
        JsonNode node = header.get("schemaVersion");
        if (node == null || !node.isTextual()) {
            throw fail(IntegrationErrorCode.INVALID_ENVELOPE,
                    "header.schemaVersion is required and must be a string", correlationId,
                    "header.schemaVersion", "is required and must be a string");
        }
        String value = node.textValue();
        if (!SCHEMA_VERSION_PATTERN.matcher(value).matches()) {
            throw fail(IntegrationErrorCode.INVALID_ENVELOPE,
                    "header.schemaVersion has an invalid format", correlationId,
                    "header.schemaVersion", "must be MAJOR.MINOR");
        }
        if (!type.supportsVersion(value)) {
            throw fail(IntegrationErrorCode.UNSUPPORTED_SCHEMA_VERSION,
                    "Unsupported schemaVersion " + value + " for " + type.wireName(), correlationId,
                    "header.schemaVersion", "supported versions: " + type.supportedVersions());
        }
        return value;
    }

    private EnvelopeHeader parseHeader(JsonNode header, IntegrationMessageType type,
                                       String messageType, String schemaVersion, String correlationId) {
        requireExactObject(header, "header", HEADER_REQUIRED, HEADER_OPTIONAL,
                IntegrationErrorCode.INVALID_ENVELOPE, correlationId);

        String messageId = requireUuid(header, "messageId", "header", correlationId);
        String echoedCorrelationId = requireUuid(header, "correlationId", "header", correlationId);
        String causationId = optionalUuidOrNull(header, "causationId", "header", correlationId);
        Instant timestamp = requireTimestamp(header, "timestamp", "header", correlationId);
        String source = requireString(header, "source", "header", SOURCE_PATTERN, 2, 40,
                IntegrationErrorCode.INVALID_ENVELOPE, correlationId);
        String target = requireString(header, "target", "header", SOURCE_PATTERN, 2, 40,
                IntegrationErrorCode.INVALID_ENVELOPE, correlationId);
        String idempotencyKey = requireString(header, "idempotencyKey", "header",
                IDEMPOTENCY_KEY_PATTERN, 8, 128, IntegrationErrorCode.INVALID_ENVELOPE, correlationId);

        switch (type) {
            case CLAIM_SURVEY_REQUEST -> {
                if (!"INSURANCE_MS".equals(source)) {
                    throw fail(IntegrationErrorCode.INVALID_ENVELOPE,
                            "header.source must be INSURANCE_MS for " + type.wireName(), correlationId,
                            "header.source", "must be INSURANCE_MS");
                }
            }
            case CLAIM_SURVEY_RESULT -> {
                if (!"XBANK".equals(source)) {
                    throw fail(IntegrationErrorCode.INVALID_ENVELOPE,
                            "header.source must be XBANK for " + type.wireName(), correlationId,
                            "header.source", "must be XBANK");
                }
                if (!"INSURANCE_MS".equals(target)) {
                    throw fail(IntegrationErrorCode.INVALID_ENVELOPE,
                            "header.target must be INSURANCE_MS for " + type.wireName(), correlationId,
                            "header.target", "must be INSURANCE_MS");
                }
                if (causationId == null) {
                    throw fail(IntegrationErrorCode.INVALID_ENVELOPE,
                            "header.causationId is required for " + type.wireName(), correlationId,
                            "header.causationId", "is required for " + type.wireName());
                }
            }
        }

        return new EnvelopeHeader(
                UUID.fromString(messageId),
                UUID.fromString(echoedCorrelationId),
                causationId == null ? null : UUID.fromString(causationId),
                messageType,
                schemaVersion,
                timestamp,
                source,
                target,
                idempotencyKey);
    }

    private RequestMetadata parseMetadata(JsonNode metadata, IntegrationMessageType type,
                                           String correlationId) {
        requireExactObject(metadata, "request.metadata", METADATA_REQUIRED, Set.of(),
                IntegrationErrorCode.INVALID_ENVELOPE, correlationId);

        String source = requireString(metadata, "source", "request.metadata", null, 1, 60,
                IntegrationErrorCode.INVALID_ENVELOPE, correlationId);
        switch (type) {
            case CLAIM_SURVEY_REQUEST -> {
                if (!REQUEST_SOURCE_CHANNELS.contains(source)) {
                    throw fail(IntegrationErrorCode.INVALID_ENVELOPE,
                            "request.metadata.source is not allowed for " + type.wireName(), correlationId,
                            "request.metadata.source",
                            "must be one of " + REQUEST_SOURCE_CHANNELS);
                }
            }
            case CLAIM_SURVEY_RESULT -> {
                if (!"XBANK_CALLBACK".equals(source)) {
                    throw fail(IntegrationErrorCode.INVALID_ENVELOPE,
                            "request.metadata.source must be XBANK_CALLBACK for " + type.wireName(),
                            correlationId, "request.metadata.source", "must be XBANK_CALLBACK");
                }
            }
        }

        String company = requireString(metadata, "company", "request.metadata",
                COMPANY_PATTERN, 2, 40, IntegrationErrorCode.INVALID_ENVELOPE, correlationId);

        JsonNode actorNode = metadata.get("actor");
        requireObject(actorNode, "request.metadata.actor", IntegrationErrorCode.INVALID_ENVELOPE, correlationId);
        Actor actor = parseActor(actorNode, type, correlationId);
        return new RequestMetadata(source, company, actor);
    }

    private Actor parseActor(JsonNode actorNode, IntegrationMessageType type, String correlationId) {
        requireExactObject(actorNode, "request.metadata.actor", ACTOR_REQUIRED, ACTOR_OPTIONAL,
                IntegrationErrorCode.INVALID_ENVELOPE, correlationId);

        String typeText = requireString(actorNode, "type", "request.metadata.actor", null, 1, 20,
                IntegrationErrorCode.INVALID_ENVELOPE, correlationId);
        ActorType actorType;
        try {
            actorType = ActorType.valueOf(typeText);
        } catch (IllegalArgumentException ex) {
            throw fail(IntegrationErrorCode.INVALID_ENVELOPE,
                    "request.metadata.actor.type is invalid", correlationId,
                    "request.metadata.actor.type", "must be USER or SERVICE");
        }
        String actorId = requireString(actorNode, "id", "request.metadata.actor", null, 1, 100,
                IntegrationErrorCode.INVALID_ENVELOPE, correlationId);
        String role = optionalString(actorNode, "role", "request.metadata.actor", null, 0, 40,
                IntegrationErrorCode.INVALID_ENVELOPE, correlationId);

        if (type == IntegrationMessageType.CLAIM_SURVEY_RESULT) {
            if (actorType != ActorType.SERVICE) {
                throw fail(IntegrationErrorCode.INVALID_ENVELOPE,
                        "request.metadata.actor.type must be SERVICE for " + type.wireName(),
                        correlationId, "request.metadata.actor.type", "must be SERVICE");
            }
            if (!"XBANK:CALLBACK".equals(actorId)) {
                throw fail(IntegrationErrorCode.INVALID_ENVELOPE,
                        "request.metadata.actor.id must be XBANK:CALLBACK for " + type.wireName(),
                        correlationId, "request.metadata.actor.id", "must be XBANK:CALLBACK");
            }
        }
        return new Actor(actorType, actorId, role);
    }

    private ClaimSurveyRequestPayload parseSurveyRequestPayload(JsonNode payload, String correlationId) {
        final String path = "request.payload";
        requireExactObject(payload, path, SURVEY_REQUEST_REQUIRED, SURVEY_REQUEST_OPTIONAL,
                IntegrationErrorCode.PAYLOAD_INVALID, correlationId);

        String claimNumber = requireString(payload, "claimNumber", path, CLAIM_NUMBER_PATTERN, 1,
                Integer.MAX_VALUE, IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        String policyNumber = requireString(payload, "policyNumber", path, POLICY_NUMBER_PATTERN, 1,
                Integer.MAX_VALUE, IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        LocalDate incidentDate = requireDate(payload, "incidentDate", path, correlationId);
        String surveyTypeText = requireString(payload, "surveyType", path, null, 1, 50,
                IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        ClaimSurveyRequestPayload.SurveyType surveyType;
        try {
            surveyType = ClaimSurveyRequestPayload.SurveyType.valueOf(surveyTypeText);
        } catch (IllegalArgumentException ex) {
            throw fail(IntegrationErrorCode.PAYLOAD_INVALID,
                    "request.payload.surveyType is invalid", correlationId,
                    "request.payload.surveyType", "must be a supported survey type");
        }

        JsonNode vehicleNode = payload.get("vehicle");
        requireObject(vehicleNode, path + ".vehicle", IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        ClaimSurveyRequestPayload.Vehicle vehicle = parseVehicle(vehicleNode, correlationId);

        ClaimSurveyRequestPayload.IncidentLocation incidentLocation = null;
        if (payload.has("incidentLocation")) {
            JsonNode locationNode = payload.get("incidentLocation");
            requireObject(locationNode, path + ".incidentLocation",
                    IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
            requireExactObject(locationNode, path + ".incidentLocation", LOCATION_REQUIRED, LOCATION_OPTIONAL,
                    IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
            String city = requireString(locationNode, "city", path + ".incidentLocation", null, 1, 80,
                    IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
            String state = optionalString(locationNode, "state", path + ".incidentLocation", null, 2, 80,
                    IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
            incidentLocation = new ClaimSurveyRequestPayload.IncidentLocation(city, state);
        }

        Money claimAmount = parseMoney(payload.get("claimAmount"), path + ".claimAmount", correlationId);

        ClaimSurveyRequestPayload.Contact contact = null;
        if (payload.has("contact")) {
            JsonNode contactNode = payload.get("contact");
            requireObject(contactNode, path + ".contact",
                    IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
            requireExactObject(contactNode, path + ".contact", Set.of(), CONTACT_FIELDS,
                    IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
            String name = optionalString(contactNode, "name", path + ".contact", null, 1, 120,
                    IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
            String mobile = optionalString(contactNode, "mobile", path + ".contact", MOBILE_PATTERN,
                    7, 16, IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
            String email = optionalString(contactNode, "email", path + ".contact", EMAIL_PATTERN,
                    1, 254, IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
            contact = new ClaimSurveyRequestPayload.Contact(name, mobile, email);
        }

        return new ClaimSurveyRequestPayload(
                claimNumber, policyNumber, incidentDate, surveyType, vehicle,
                incidentLocation, claimAmount, contact);
    }

    private ClaimSurveyRequestPayload.Vehicle parseVehicle(JsonNode vehicle, String correlationId) {
        final String path = "request.payload.vehicle";
        requireExactObject(vehicle, path, VEHICLE_REQUIRED, VEHICLE_OPTIONAL,
                IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        String registrationNumber = requireString(vehicle, "registrationNumber", path,
                REGISTRATION_PATTERN, 4, 20, IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        String make = requireString(vehicle, "make", path, null, 1, 60,
                IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        String model = requireString(vehicle, "model", path, null, 1, 60,
                IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        Integer manufactureYear = null;
        if (vehicle.has("manufactureYear")) {
            JsonNode yearNode = vehicle.get("manufactureYear");
            if (!yearNode.isIntegralNumber() || !yearNode.canConvertToInt()) {
                throw fail(IntegrationErrorCode.PAYLOAD_INVALID,
                        "request.payload.vehicle.manufactureYear must be an integer", correlationId,
                        path + ".manufactureYear", "must be an integer");
            }
            int year = yearNode.intValue();
            if (year < 1900 || year > 2100) {
                throw fail(IntegrationErrorCode.PAYLOAD_INVALID,
                        "request.payload.vehicle.manufactureYear is out of range", correlationId,
                        path + ".manufactureYear", "must be between 1900 and 2100");
            }
            manufactureYear = year;
        }
        return new ClaimSurveyRequestPayload.Vehicle(registrationNumber, make, model, manufactureYear);
    }

    private ClaimSurveyResultPayload parseSurveyResultPayload(JsonNode payload, String correlationId) {
        final String path = "request.payload";
        requireExactObject(payload, path, SURVEY_RESULT_REQUIRED, SURVEY_RESULT_OPTIONAL,
                IntegrationErrorCode.PAYLOAD_INVALID, correlationId);

        String claimNumber = requireString(payload, "claimNumber", path, CLAIM_NUMBER_PATTERN, 1,
                Integer.MAX_VALUE, IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        String partnerReference = requireString(payload, "partnerReference", path, null, 1, 64,
                IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        String surveyStatusText = requireString(payload, "surveyStatus", path, null, 1, 20,
                IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        ClaimSurveyResultPayload.SurveyStatus surveyStatus;
        try {
            surveyStatus = ClaimSurveyResultPayload.SurveyStatus.valueOf(surveyStatusText);
        } catch (IllegalArgumentException ex) {
            throw fail(IntegrationErrorCode.PAYLOAD_INVALID,
                    "request.payload.surveyStatus is invalid", correlationId,
                    "request.payload.surveyStatus", "must be COMPLETED or FAILED");
        }

        Instant surveyedAt = null;
        if (payload.has("surveyedAt")) {
            surveyedAt = requireTimestamp(payload, "surveyedAt", path, correlationId,
                    IntegrationErrorCode.PAYLOAD_INVALID);
        }

        ClaimSurveyResultPayload.Surveyor surveyor = null;
        if (payload.has("surveyor")) {
            JsonNode surveyorNode = payload.get("surveyor");
            requireObject(surveyorNode, path + ".surveyor",
                    IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
            requireExactObject(surveyorNode, path + ".surveyor", SURVEYOR_REQUIRED, Set.of(),
                    IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
            String name = requireString(surveyorNode, "name", path + ".surveyor", null, 1, 120,
                    IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
            String registrationNumber = requireString(surveyorNode, "registrationNumber",
                    path + ".surveyor", null, 1, 60, IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
            surveyor = new ClaimSurveyResultPayload.Surveyor(name, registrationNumber);
        }

        ClaimSurveyResultPayload.Assessment assessment = null;
        if (payload.has("assessment")) {
            assessment = parseAssessment(payload.get("assessment"), path + ".assessment", correlationId);
        }

        String remarks = optionalString(payload, "remarks", path, null, 0, 1000,
                IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        String failureReason = optionalString(payload, "failureReason", path, null, 1, 500,
                IntegrationErrorCode.PAYLOAD_INVALID, correlationId);

        if (surveyStatus == ClaimSurveyResultPayload.SurveyStatus.COMPLETED) {
            if (surveyedAt == null) {
                throw fail(IntegrationErrorCode.PAYLOAD_INVALID,
                        "request.payload.surveyedAt is required when surveyStatus is COMPLETED",
                        correlationId, path + ".surveyedAt", "is required when surveyStatus is COMPLETED");
            }
            if (surveyor == null) {
                throw fail(IntegrationErrorCode.PAYLOAD_INVALID,
                        "request.payload.surveyor is required when surveyStatus is COMPLETED",
                        correlationId, path + ".surveyor", "is required when surveyStatus is COMPLETED");
            }
            if (assessment == null) {
                throw fail(IntegrationErrorCode.PAYLOAD_INVALID,
                        "request.payload.assessment is required when surveyStatus is COMPLETED",
                        correlationId, path + ".assessment", "is required when surveyStatus is COMPLETED");
            }
        } else if (surveyStatus == ClaimSurveyResultPayload.SurveyStatus.FAILED) {
            if (failureReason == null) {
                throw fail(IntegrationErrorCode.PAYLOAD_INVALID,
                        "request.payload.failureReason is required when surveyStatus is FAILED",
                        correlationId, path + ".failureReason", "is required when surveyStatus is FAILED");
            }
            if (payload.has("assessment")) {
                throw fail(IntegrationErrorCode.PAYLOAD_INVALID,
                        "request.payload.assessment is forbidden when surveyStatus is FAILED",
                        correlationId, path + ".assessment", "must be absent when surveyStatus is FAILED");
            }
        }

        return new ClaimSurveyResultPayload(
                claimNumber, partnerReference, surveyStatus, surveyedAt,
                surveyor, assessment, remarks, failureReason);
    }

    private ClaimSurveyResultPayload.Assessment parseAssessment(JsonNode node, String path,
                                                                String correlationId) {
        requireObject(node, path, IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        requireExactObject(node, path, ASSESSMENT_REQUIRED, Set.of(),
                IntegrationErrorCode.PAYLOAD_INVALID, correlationId);

        JsonNode repairableNode = node.get("repairable");
        if (repairableNode == null || !repairableNode.isBoolean()) {
            throw fail(IntegrationErrorCode.PAYLOAD_INVALID,
                    path + ".repairable must be a boolean", correlationId,
                    path + ".repairable", "must be a boolean");
        }
        JsonNode totalLossNode = node.get("totalLoss");
        if (totalLossNode == null || !totalLossNode.isBoolean()) {
            throw fail(IntegrationErrorCode.PAYLOAD_INVALID,
                    path + ".totalLoss must be a boolean", correlationId,
                    path + ".totalLoss", "must be a boolean");
        }
        Money estimatedRepairCost = parseMoney(node.get("estimatedRepairCost"),
                path + ".estimatedRepairCost", correlationId);
        String recommendationText = requireString(node, "recommendation", path, null, 1, 20,
                IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        ClaimSurveyResultPayload.Recommendation recommendation;
        try {
            recommendation = ClaimSurveyResultPayload.Recommendation.valueOf(recommendationText);
        } catch (IllegalArgumentException ex) {
            throw fail(IntegrationErrorCode.PAYLOAD_INVALID,
                    path + ".recommendation is invalid", correlationId,
                    path + ".recommendation", "must be APPROVE, PARTIAL, REJECT or REFER");
        }
        return new ClaimSurveyResultPayload.Assessment(
                repairableNode.booleanValue(), totalLossNode.booleanValue(),
                estimatedRepairCost, recommendation);
    }

    private Money parseMoney(JsonNode node, String path, String correlationId) {
        requireObject(node, path, IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        requireExactObject(node, path, MONEY_REQUIRED, Set.of(),
                IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        String amount = requireString(node, "amount", path, AMOUNT_PATTERN, 1,
                Integer.MAX_VALUE, IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        String currency = requireString(node, "currency", path, CURRENCY_PATTERN, 3, 3,
                IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        return new Money(amount, currency);
    }

    // ---- primitive JSON helpers -------------------------------------------

    private void requireExactObject(JsonNode node, String path, Set<String> required,
                                    Set<String> optional, IntegrationErrorCode code,
                                    String correlationId) {
        for (String field : required) {
            if (!node.has(field)) {
                throw fail(code, fieldPath(path, field) + " is required", correlationId,
                        fieldPath(path, field), "is required");
            }
        }
        Set<String> allowed = new LinkedHashSet<>(required);
        allowed.addAll(optional);
        node.fieldNames().forEachRemaining(field -> {
            if (!allowed.contains(field)) {
                throw fail(code, "Unknown field " + fieldPath(path, field), correlationId,
                        fieldPath(path, field), "unknown field");
            }
        });
    }

    private void requireObject(JsonNode node, String path, IntegrationErrorCode code,
                               String correlationId) {
        if (node == null || !node.isObject()) {
            throw fail(code, path + " must be a JSON object", correlationId,
                    path, "must be a JSON object");
        }
    }

    private String requireUuid(JsonNode obj, String field, String parent, String correlationId) {
        String value = requireString(obj, field, parent, UUID_PATTERN, 36, 36,
                IntegrationErrorCode.INVALID_ENVELOPE, correlationId);
        return value;
    }

    private String optionalUuidOrNull(JsonNode obj, String field, String parent, String correlationId) {
        if (!obj.has(field)) {
            return null;
        }
        JsonNode node = obj.get(field);
        if (node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw fail(IntegrationErrorCode.INVALID_ENVELOPE,
                    fieldPath(parent, field) + " must be a UUID or null", correlationId,
                    fieldPath(parent, field), "must be a UUID or null");
        }
        String value = node.textValue();
        if (!UUID_PATTERN.matcher(value).matches()) {
            throw fail(IntegrationErrorCode.INVALID_ENVELOPE,
                    fieldPath(parent, field) + " must be a lowercase UUID", correlationId,
                    fieldPath(parent, field), "must be a lowercase UUID");
        }
        return value;
    }

    private Instant requireTimestamp(JsonNode obj, String field, String parent, String correlationId) {
        return requireTimestamp(obj, field, parent, correlationId, IntegrationErrorCode.INVALID_ENVELOPE);
    }

    private Instant requireTimestamp(JsonNode obj, String field, String parent, String correlationId,
                                     IntegrationErrorCode code) {
        String value = requireString(obj, field, parent, TIMESTAMP_PATTERN, 20, 24,
                code, correlationId);
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException ex) {
            throw fail(code, fieldPath(parent, field) + " is not a valid UTC timestamp",
                    correlationId, fieldPath(parent, field), "must be a valid UTC timestamp");
        }
    }

    private LocalDate requireDate(JsonNode obj, String field, String parent, String correlationId) {
        String value = requireString(obj, field, parent, DATE_PATTERN, 10, 10,
                IntegrationErrorCode.PAYLOAD_INVALID, correlationId);
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException ex) {
            throw fail(IntegrationErrorCode.PAYLOAD_INVALID,
                    fieldPath(parent, field) + " is not a valid date", correlationId,
                    fieldPath(parent, field), "must be a valid YYYY-MM-DD date");
        }
    }

    private String requireString(JsonNode obj, String field, String parent, Pattern pattern,
                                 int minLength, int maxLength, IntegrationErrorCode code,
                                 String correlationId) {
        JsonNode node = obj.get(field);
        if (node == null || !node.isTextual()) {
            throw fail(code, fieldPath(parent, field) + " is required and must be a string",
                    correlationId, fieldPath(parent, field), "is required and must be a string");
        }
        String value = node.textValue();
        if (value.length() < minLength || value.length() > maxLength) {
            throw fail(code, fieldPath(parent, field) + " has an invalid length",
                    correlationId, fieldPath(parent, field),
                    "length must be between " + minLength + " and " + maxLength);
        }
        if (pattern != null && !pattern.matcher(value).matches()) {
            throw fail(code, fieldPath(parent, field) + " has an invalid format",
                    correlationId, fieldPath(parent, field), "must match " + pattern.pattern());
        }
        return value;
    }

    private String optionalString(JsonNode obj, String field, String parent, Pattern pattern,
                                  int minLength, int maxLength, IntegrationErrorCode code,
                                  String correlationId) {
        if (!obj.has(field)) {
            return null;
        }
        return requireString(obj, field, parent, pattern, minLength, maxLength, code, correlationId);
    }

    private String extractCorrelationId(JsonNode header) {
        JsonNode node = header.get("correlationId");
        if (node != null && node.isTextual() && UUID_PATTERN.matcher(node.textValue()).matches()) {
            return node.textValue();
        }
        return null;
    }

    private String fieldPath(String parent, String field) {
        return "$".equals(parent) ? field : parent + "." + field;
    }

    private IntegrationException fail(IntegrationErrorCode code, String message, String correlationId,
                                      String field, String issue) {
        return new IntegrationException(code, message, correlationId,
                List.of(new IntegrationErrorDetail(field, issue)));
    }

    private void beanValidate(IntegrationEnvelope envelope) {
        Set<ConstraintViolation<IntegrationEnvelope>> violations = beanValidator.validate(envelope);
        if (violations.isEmpty()) {
            return;
        }
        ConstraintViolation<IntegrationEnvelope> violation = violations.stream()
                .min(Comparator.comparing(v -> v.getPropertyPath().toString()))
                .orElseThrow();
        String path = violation.getPropertyPath().toString();
        String field = path.isBlank() ? "$" : path;
        IntegrationErrorCode code = path.startsWith("request.payload")
                ? IntegrationErrorCode.PAYLOAD_INVALID
                : IntegrationErrorCode.INVALID_ENVELOPE;
        throw fail(code, "Envelope failed validation: " + field + " " + violation.getMessage(),
                envelope.header() == null || envelope.header().correlationId() == null
                        ? null : envelope.header().correlationId().toString(),
                field, violation.getMessage());
    }
}
