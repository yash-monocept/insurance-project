package com.insurance.insurancemgmt.integration.lambda;

import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse.BatchItemFailure;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Exercises the Lambda bridge against a real local HTTP server (JDK
 * HttpServer), covering the full request path: SQS attribute parsing, partner
 * signature verification, fresh signing for MS, Lambda service credential
 * headers and partial batch failure.
 */
class CallbackBridgeHandlerTest {

    private static final String PARTNER_SECRET = "partner-active-secret";
    private static final String PARTNER_KEY_ID = "xbank-2026-01";
    private static final String LAMBDA_SECRET = "lambda-service-secret";
    private static final String LAMBDA_KEY_ID = "lambda-key-1";
    private static final Instant NOW = Instant.parse("2026-12-30T10:22:00Z");
    private static final String MESSAGE_TIMESTAMP = "2026-12-30T10:15:30Z";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<CapturedRequest> captured = new CopyOnWriteArrayList<>();
    private final AtomicInteger responseStatus = new AtomicInteger(200);

    private HttpServer server;
    private CallbackBridgeHandler handler;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/integration/callbacks", this::handle);
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort()
                + "/internal/integration/callbacks";
        handler = new CallbackBridgeHandler(new CallbackBridgeHandler.Config(
                url, LAMBDA_KEY_ID, LAMBDA_SECRET, PARTNER_KEY_ID, PARTNER_SECRET,
                5, Clock.fixed(NOW, ZoneOffset.UTC)));
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        byte[] body = exchange.getRequestBody().readAllBytes();
        captured.add(new CapturedRequest(
                exchange.getRequestMethod(),
                exchange.getRequestURI().toString(),
                exchange.getRequestHeaders().getFirst("X-Partner-Key-Id"),
                exchange.getRequestHeaders().getFirst("X-Partner-Timestamp"),
                exchange.getRequestHeaders().getFirst("X-Partner-Signature"),
                exchange.getRequestHeaders().getFirst("X-Lambda-Key-Id"),
                exchange.getRequestHeaders().getFirst("X-Lambda-Timestamp"),
                exchange.getRequestHeaders().getFirst("X-Lambda-Signature"),
                exchange.getRequestHeaders().getFirst("X-Correlation-Id"),
                exchange.getRequestHeaders().getFirst("Content-Type"),
                body));
        int status = responseStatus.get();
        byte[] response = "{\"success\":true}".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, response.length);
        exchange.getResponseBody().write(response);
        exchange.close();
    }

    private String validEnvelopeJson(String correlationId) throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "header", Map.of(
                        "messageId", UUID.randomUUID().toString(),
                        "correlationId", correlationId,
                        "causationId", UUID.randomUUID().toString(),
                        "messageType", "CLAIM.SURVEY.RESULT",
                        "schemaVersion", "1.0",
                        "timestamp", "2026-12-30T10:15:30Z",
                        "source", "XBANK",
                        "target", "INSURANCE_MS",
                        "idempotencyKey", "xbank:survey-result:XB-SURV-7781"
                ),
                "request", Map.of(
                        "metadata", Map.of(
                                "source", "XBANK_CALLBACK",
                                "company", "XBANK",
                                "actor", Map.of("type", "SERVICE", "id", "XBANK:CALLBACK", "role", "PARTNER")
                        ),
                        "payload", Map.of(
                                "claimNumber", "CLM-2026-000123",
                                "partnerReference", "XB-SURV-7781",
                                "surveyStatus", "COMPLETED",
                                "surveyedAt", "2026-12-30T10:55:00Z",
                                "surveyor", Map.of("name", "R. Menon", "registrationNumber", "SURV-KA-2211"),
                                "assessment", Map.of(
                                        "repairable", true,
                                        "totalLoss", false,
                                        "estimatedRepairCost", Map.of("amount", "62000.00", "currency", "INR"),
                                        "recommendation", "PARTIAL"
                                )
                        )
                )
        ));
    }

    private static SQSEvent.MessageAttribute attribute(String value) {
        SQSEvent.MessageAttribute attribute = new SQSEvent.MessageAttribute();
        attribute.setStringValue(value);
        attribute.setDataType("String");
        return attribute;
    }

    private static SQSEvent.SQSMessage message(String messageId, String body,
                                               Map<String, SQSEvent.MessageAttribute> attributes) {
        SQSEvent.SQSMessage message = new SQSEvent.SQSMessage();
        message.setMessageId(messageId);
        message.setBody(body);
        message.setMessageAttributes(attributes);
        return message;
    }

    private SQSEvent.SQSMessage validMessage(String messageId, String body) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String signature = CallbackBridgeHandler.PartnerHmacSigner.sign(
                PARTNER_SECRET, MESSAGE_TIMESTAMP, bytes);
        return message(messageId, body, Map.of(
                "keyId", attribute(PARTNER_KEY_ID),
                "timestamp", attribute(MESSAGE_TIMESTAMP),
                "signature", attribute(signature)));
    }

    private static SQSEvent event(SQSEvent.SQSMessage... messages) {
        SQSEvent event = new SQSEvent();
        event.setRecords(List.of(messages));
        return event;
    }

    @Test
    void processesValidSqsMessageAndCallsMsWithFreshlySignedHeaders() throws Exception {
        String correlationId = UUID.randomUUID().toString();
        String body = validEnvelopeJson(correlationId);

        SQSBatchResponse response = handler.handleRequest(
                event(validMessage("msg-1", body)), null);

        assertThat(response.getBatchItemFailures()).isEmpty();
        assertThat(captured).hasSize(1);
        CapturedRequest sent = captured.get(0);
        assertThat(sent.method()).isEqualTo("POST");
        assertThat(sent.path()).isEqualTo("/internal/integration/callbacks");
        assertThat(sent.partnerKeyId()).isEqualTo(PARTNER_KEY_ID);
        assertThat(sent.partnerTimestamp()).isEqualTo("2026-12-30T10:22:00Z");
        // Fresh signature uses the current clock, not the stale SQS attribute timestamp.
        assertThat(sent.partnerSignature()).isNotEqualTo(
                CallbackBridgeHandler.PartnerHmacSigner.sign(
                        PARTNER_SECRET, MESSAGE_TIMESTAMP, body.getBytes(StandardCharsets.UTF_8)));
        assertThat(CallbackBridgeHandler.PartnerHmacSigner.verify(
                PARTNER_SECRET, sent.partnerTimestamp(), sent.body(), sent.partnerSignature())).isTrue();
        assertThat(sent.lambdaKeyId()).isEqualTo(LAMBDA_KEY_ID);
        assertThat(sent.lambdaTimestamp()).isEqualTo("2026-12-30T10:22:00Z");
        assertThat(CallbackBridgeHandler.PartnerHmacSigner.verify(
                LAMBDA_SECRET, sent.lambdaTimestamp(), sent.body(), sent.lambdaSignature())).isTrue();
        assertThat(sent.correlationId()).isEqualTo(correlationId);
        assertThat(sent.contentType()).startsWith("application/json");
        assertThat(sent.body()).isEqualTo(body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void reportsBatchItemFailureForInvalidPartnerSignatureWithoutCallingMs() throws Exception {
        String body = validEnvelopeJson(UUID.randomUUID().toString());
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String badSignature = CallbackBridgeHandler.PartnerHmacSigner.sign(
                "wrong-secret", MESSAGE_TIMESTAMP, bytes);

        SQSBatchResponse response = handler.handleRequest(
                event(message("bad-msg-1", body, Map.of(
                        "keyId", attribute(PARTNER_KEY_ID),
                        "timestamp", attribute(MESSAGE_TIMESTAMP),
                        "signature", attribute(badSignature)))),
                null);

        assertThat(response.getBatchItemFailures())
                .extracting(BatchItemFailure::getItemIdentifier)
                .containsExactly("bad-msg-1");
        assertThat(captured).isEmpty();
    }

    @Test
    void reportsBatchItemFailureForMissingSignatureAttributes() {
        SQSBatchResponse response = handler.handleRequest(
                event(message("no-sig-msg", "{\"header\":{}}", Map.of())),
                null);

        assertThat(response.getBatchItemFailures())
                .extracting(BatchItemFailure::getItemIdentifier)
                .containsExactly("no-sig-msg");
        assertThat(captured).isEmpty();
    }

    @Test
    void rejectsUnknownKeyIdWithoutCallingMs() throws Exception {
        String body = validEnvelopeJson(UUID.randomUUID().toString());
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String signature = CallbackBridgeHandler.PartnerHmacSigner.sign(
                PARTNER_SECRET, MESSAGE_TIMESTAMP, bytes);

        SQSBatchResponse response = handler.handleRequest(
                event(message("unknown-key-msg", body, Map.of(
                        "keyId", attribute("unknown-key-id"),
                        "timestamp", attribute(MESSAGE_TIMESTAMP),
                        "signature", attribute(signature)))),
                null);

        assertThat(response.getBatchItemFailures())
                .extracting(BatchItemFailure::getItemIdentifier)
                .containsExactly("unknown-key-msg");
        assertThat(captured).isEmpty();
    }

    @Test
    void reportsFailureWhenMsReturnsServerError() throws Exception {
        responseStatus.set(500);
        String body = validEnvelopeJson(UUID.randomUUID().toString());

        SQSBatchResponse response = handler.handleRequest(
                event(validMessage("ms-error-msg", body)), null);

        assertThat(response.getBatchItemFailures())
                .extracting(BatchItemFailure::getItemIdentifier)
                .containsExactly("ms-error-msg");
    }

    @Test
    void reportsOnlyFailedMessagesInPartialBatch() throws Exception {
        String goodBody = validEnvelopeJson(UUID.randomUUID().toString());
        SQSEvent.SQSMessage good = validMessage("good-msg", goodBody);
        SQSEvent.SQSMessage bad = message("bad-msg", "{\"header\":{\"correlationId\":\""
                + UUID.randomUUID() + "\"}}", Map.of());

        SQSBatchResponse response = handler.handleRequest(event(good, bad), null);

        assertThat(response.getBatchItemFailures())
                .extracting(BatchItemFailure::getItemIdentifier)
                .containsExactly("bad-msg");
        assertThat(captured).hasSize(1);
    }

    @Test
    void configFailsFastWhenRequiredEnvironmentValueIsMissing() {
        assertThatThrownBy(() -> new CallbackBridgeHandler(new CallbackBridgeHandler.Config(
                null, LAMBDA_KEY_ID, LAMBDA_SECRET, PARTNER_KEY_ID, PARTNER_SECRET,
                5, Clock.systemUTC())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MS_CALLBACK_URL");
    }

    @Test
    void configReadsEnvironmentMapAndDefaultsTimeout() {
        Map<String, String> env = Map.of(
                "MS_CALLBACK_URL", "http://localhost:8080/internal/integration/callbacks",
                "LAMBDA_SERVICE_KEY_ID", LAMBDA_KEY_ID,
                "LAMBDA_SERVICE_SECRET", LAMBDA_SECRET,
                "PARTNER_ACTIVE_KEY_ID", PARTNER_KEY_ID,
                "PARTNER_ACTIVE_KEY_SECRET", PARTNER_SECRET);
        CallbackBridgeHandler.Config config = CallbackBridgeHandler.Config.fromEnvironment(
                env, Clock.fixed(NOW, ZoneOffset.UTC));
        assertThat(config.callbackTimeoutSeconds()).isEqualTo(30);
        assertThat(config.requirePartnerKeyId()).isEqualTo(PARTNER_KEY_ID);
        assertThat(new CallbackBridgeHandler(config)).isNotNull();
    }

    private record CapturedRequest(
            String method,
            String path,
            String partnerKeyId,
            String partnerTimestamp,
            String partnerSignature,
            String lambdaKeyId,
            String lambdaTimestamp,
            String lambdaSignature,
            String correlationId,
            String contentType,
            byte[] body) {
    }
}
