package com.insurance.insurancemgmt.integration.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.insurance.insurancemgmt.integration.envelope.EnvelopeValidator;
import com.insurance.insurancemgmt.integration.envelope.IntegrationEnvelope;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.support.IntegrationFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Boots the application with integration enabled on an isolated H2 database to
 * prove M4 persistence: JSONB-compatible payload round trips, compare-and-set
 * transitions with optimistic versioning and history, database uniqueness
 * constraints and idempotency replay/conflict semantics.
 */
@SpringBootTest(properties = {
        "app.integration.enabled=true",
        "spring.datasource.url=jdbc:h2:mem:integration_persistence_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;NON_KEYWORDS=USER,VALUE",
        "XBANK_NEXT_KEY_ID=xbank-2026-02",
        "XBANK_ACTIVE_KEY_SECRET=active-secret-for-test",
        "XBANK_NEXT_KEY_SECRET=next-secret-for-test"
})
class IntegrationPersistenceIntegrationTest {

    @Autowired private IntegrationRequestService requestService;
    @Autowired private IntegrationMessageService messageService;
    @Autowired private IdempotencyService idempotencyService;
    @Autowired private IntegrationRequestRepository requestRepository;
    @Autowired private IntegrationMessageRepository messageRepository;
    @Autowired private IdempotencyKeyRepository idempotencyKeyRepository;
    @Autowired private IntegrationStatusHistoryRepository historyRepository;
    @Autowired private EnvelopeValidator envelopeValidator;
    @Autowired private ObjectMapper mapper;
    @Autowired private Clock clock;

    @Test
    void wiresServicesRepositoriesAndUtcClock() {
        assertThat(requestService).isNotNull();
        assertThat(messageService).isNotNull();
        assertThat(idempotencyService).isNotNull();
        assertThat(requestRepository).isNotNull();
        assertThat(messageRepository).isNotNull();
        assertThat(idempotencyKeyRepository).isNotNull();
        assertThat(historyRepository).isNotNull();
        assertThat(clock).isNotNull();
        assertThat(clock.getZone()).isNotNull();
    }

    @Test
    void createsRequestWithJsonPayloadAndInitialHistoryEntry() throws Exception {
        UUID correlationId = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        ObjectNode payload = payload();

        IntegrationRequest created = requestService.createRequest(
                correlationId, messageId, " xbank ", "CLAIM.SURVEY.REQUEST", "1.0",
                "idem-" + UUID.randomUUID(), payload, "submitted by customer");

        assertThat(created.getId()).isNotNull();
        assertThat(created.getCorrelationId()).isEqualTo(correlationId);
        assertThat(created.getRequestMessageId()).isEqualTo(messageId);
        assertThat(created.getPartnerCode()).isEqualTo("XBANK");
        assertThat(created.getMessageType()).isEqualTo("CLAIM.SURVEY.REQUEST");
        assertThat(created.getSchemaVersion()).isEqualTo("1.0");
        assertThat(created.getStatus()).isEqualTo(IntegrationStatus.RECEIVED);
        assertThat(created.getPartnerReference()).isNull();
        assertThat(created.getFailureCode()).isNull();
        assertThat(created.getFailureMessage()).isNull();
        assertThat(created.getVersion()).isNotNull();
        assertThat(created.getCreatedAt()).isNotNull();
        assertThat(created.getUpdatedAt()).isEqualTo(created.getCreatedAt());
        assertThat(created.getCompletedAt()).isNull();

        IntegrationRequest reloaded = requestService.findByCorrelationId(correlationId).orElseThrow();
        assertThat(reloaded.getRequestPayload()).isEqualTo(payload);
        assertThat(reloaded.getRequestPayload().path("claimNumber").asText()).isEqualTo("CLM-2026-000123");
        assertThat(reloaded.getRequestPayload().path("nested").path("flag").asBoolean()).isTrue();

        List<IntegrationStatusHistory> history = requestService.history(correlationId);
        assertThat(history).hasSize(1);
        IntegrationStatusHistory initial = history.get(0);
        assertThat(initial.getRequest().getId()).isEqualTo(created.getId());
        assertThat(initial.getPreviousStatus()).isNull();
        assertThat(initial.getNewStatus()).isEqualTo(IntegrationStatus.RECEIVED);
        assertThat(initial.getReason()).isEqualTo("submitted by customer");
        assertThat(initial.getChangedAt()).isNotNull();
    }

    @Test
    void appliesFullLifecycleWithCasVersioningAndOrderedHistory() {
        UUID correlationId = UUID.randomUUID();
        IntegrationRequest created = requestService.createRequest(
                correlationId, UUID.randomUUID(), "XBANK", "CLAIM.SURVEY.REQUEST", "1.0",
                "idem-" + UUID.randomUUID(), payload());
        long version = created.getVersion();

        IntegrationStatus[] targets = {
                IntegrationStatus.VALIDATED,
                IntegrationStatus.SUBMITTED,
                IntegrationStatus.AWAITING_CALLBACK,
                IntegrationStatus.CALLBACK_RECEIVED,
                IntegrationStatus.APPLIED,
                IntegrationStatus.COMPLETED
        };
        IntegrationStatus current = IntegrationStatus.RECEIVED;
        for (IntegrationStatus target : targets) {
            IntegrationTransitionResult result = requestService.transition(
                    correlationId, current, target, "move to " + target);
            assertThat(result.applied()).isTrue();
            assertThat(result.request().getStatus()).isEqualTo(target);
            assertThat(result.request().getVersion()).isEqualTo(++version);
            assertThat(result.request().getUpdatedAt()).isNotNull();
            if (target == IntegrationStatus.COMPLETED) {
                assertThat(result.request().getCompletedAt()).isNotNull();
            } else {
                assertThat(result.request().getCompletedAt()).isNull();
            }
            current = target;
        }

        IntegrationRequest reloaded = requestRepository.findByCorrelationId(correlationId).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(IntegrationStatus.COMPLETED);
        assertThat(reloaded.getVersion()).isEqualTo(version);
        assertThat(reloaded.getCompletedAt()).isNotNull();

        List<IntegrationStatusHistory> history = requestService.history(correlationId);
        assertThat(history).extracting(IntegrationStatusHistory::getNewStatus)
                .containsExactly(IntegrationStatus.RECEIVED, IntegrationStatus.VALIDATED,
                        IntegrationStatus.SUBMITTED, IntegrationStatus.AWAITING_CALLBACK,
                        IntegrationStatus.CALLBACK_RECEIVED, IntegrationStatus.APPLIED,
                        IntegrationStatus.COMPLETED);
        assertThat(history).extracting(IntegrationStatusHistory::getPreviousStatus)
                .containsExactly(null, IntegrationStatus.RECEIVED, IntegrationStatus.VALIDATED,
                        IntegrationStatus.SUBMITTED, IntegrationStatus.AWAITING_CALLBACK,
                        IntegrationStatus.CALLBACK_RECEIVED, IntegrationStatus.APPLIED);
        assertThat(history.get(3).getReason()).isEqualTo("move to AWAITING_CALLBACK");
    }

    @Test
    void setsCompletedAtWhenTransitioningToFailureTerminalState() {
        UUID correlationId = UUID.randomUUID();
        IntegrationRequest created = requestService.createRequest(
                correlationId, UUID.randomUUID(), "XBANK", "CLAIM.SURVEY.REQUEST", "1.0",
                "idem-" + UUID.randomUUID(), payload());
        long version = created.getVersion();

        IntegrationTransitionResult failed = requestService.transition(
                correlationId, IntegrationStatus.RECEIVED, IntegrationStatus.FAILED, "validation failure");

        assertThat(failed.applied()).isTrue();
        assertThat(failed.request().getStatus()).isEqualTo(IntegrationStatus.FAILED);
        assertThat(failed.request().getVersion()).isEqualTo(version + 1);
        assertThat(failed.request().getCompletedAt()).isNotNull();
    }

    @Test
    void staleExpectedStatusReturnsAppliedFalseWithoutAppendingHistory() {
        UUID correlationId = UUID.randomUUID();
        requestService.createRequest(
                correlationId, UUID.randomUUID(), "XBANK", "CLAIM.SURVEY.REQUEST", "1.0",
                "idem-" + UUID.randomUUID(), payload());
        assertThat(requestService.transition(correlationId, IntegrationStatus.RECEIVED,
                IntegrationStatus.VALIDATED, "ok").applied()).isTrue();

        IntegrationTransitionResult stale = requestService.transition(
                correlationId, IntegrationStatus.RECEIVED, IntegrationStatus.FAILED, "stale retry");

        assertThat(stale.applied()).isFalse();
        assertThat(stale.request().getStatus()).isEqualTo(IntegrationStatus.VALIDATED);
        assertThat(requestService.history(correlationId)).hasSize(2);
    }

    @Test
    void rejectsIllegalTransitionBeforeTouchingDatabaseOrHistory() {
        UUID correlationId = UUID.randomUUID();
        IntegrationRequest created = requestService.createRequest(
                correlationId, UUID.randomUUID(), "XBANK", "CLAIM.SURVEY.REQUEST", "1.0",
                "idem-" + UUID.randomUUID(), payload());
        long version = created.getVersion();

        assertThatThrownBy(() -> requestService.transition(
                correlationId, IntegrationStatus.RECEIVED, IntegrationStatus.COMPLETED, "skip"))
                .isInstanceOfSatisfying(IllegalIntegrationTransitionException.class, ex -> {
                    assertThat(ex.getFrom()).isEqualTo(IntegrationStatus.RECEIVED);
                    assertThat(ex.getTo()).isEqualTo(IntegrationStatus.COMPLETED);
                });

        IntegrationRequest current = requestRepository.findByCorrelationId(correlationId).orElseThrow();
        assertThat(current.getStatus()).isEqualTo(IntegrationStatus.RECEIVED);
        assertThat(current.getVersion()).isEqualTo(version);
        assertThat(requestService.history(correlationId)).hasSize(1);
    }

    @Test
    void transitionOfUnknownCorrelationIdReportsNotFound() {
        UUID missing = UUID.randomUUID();

        assertThatThrownBy(() -> requestService.transition(
                missing, IntegrationStatus.RECEIVED, IntegrationStatus.VALIDATED, "unknown"))
                .isInstanceOf(IntegrationRequestNotFoundException.class)
                .hasMessageContaining(missing.toString());
    }

    @Test
    void enforcesUniqueCorrelationIdForRequests() {
        UUID correlationId = UUID.randomUUID();
        requestService.createRequest(
                correlationId, UUID.randomUUID(), "XBANK", "CLAIM.SURVEY.REQUEST", "1.0",
                "idem-" + UUID.randomUUID(), payload());

        assertThatThrownBy(() -> requestService.createRequest(
                correlationId, UUID.randomUUID(), "XBANK", "CLAIM.SURVEY.REQUEST", "1.0",
                "idem-" + UUID.randomUUID(), payload()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(requestRepository.count()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void recordsInboundMessageWithRawJsonAndDeduplicatesByPartnerAndMessageId() throws Exception {
        ObjectNode raw = IntegrationFixtures.validResult(mapper);
        IntegrationEnvelope envelope = envelopeValidator.validate(raw);
        UUID messageId = envelope.header().messageId();

        IntegrationMessage saved = messageService.recordInbound("xbank", envelope, raw);

        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getMessageId()).isEqualTo(messageId);
        assertThat(saved.getPartnerCode()).isEqualTo("XBANK");
        assertThat(saved.getCorrelationId()).isEqualTo(envelope.header().correlationId());
        assertThat(saved.getCausationId()).isEqualTo(envelope.header().causationId());
        assertThat(saved.getMessageType()).isEqualTo("CLAIM.SURVEY.RESULT");
        assertThat(saved.getSchemaVersion()).isEqualTo("1.0");
        assertThat(saved.getIdempotencyKey()).isEqualTo(envelope.header().idempotencyKey());
        assertThat(saved.getReceivedAt()).isNotNull();
        assertThat(saved.getRawPayload()).isEqualTo(raw);

        IntegrationMessage loaded = messageService.findMessage(" XBANK ", messageId).orElseThrow();
        assertThat(loaded.getRawPayload().path("request").path("payload").path("claimNumber").asText())
                .isEqualTo("CLM-2026-000123");
        assertThat(messageService.isDuplicate("xbank", messageId)).isTrue();
        assertThat(messageService.findByCorrelationId(envelope.header().correlationId()))
                .extracting(IntegrationMessage::getMessageId).contains(messageId);

        assertThatThrownBy(() -> messageService.recordInbound("XBANK", envelope, raw))
                .isInstanceOf(DataIntegrityViolationException.class);

        IntegrationMessage otherPartner = messageService.recordInbound("OTHER_PARTNER", envelope, raw);
        assertThat(otherPartner.getPartnerCode()).isEqualTo("OTHER_PARTNER");
        assertThat(otherPartner.getMessageId()).isEqualTo(messageId);
    }

    @Test
    void returnsEmptyForMissingMessageLookupsAndNullFilters() {
        assertThat(messageService.findMessage(null, UUID.randomUUID())).isEmpty();
        assertThat(messageService.findMessage("XBANK", null)).isEmpty();
        assertThat(messageService.findMessage("XBANK", UUID.randomUUID())).isEmpty();
        assertThat(messageService.isDuplicate("XBANK", UUID.randomUUID())).isFalse();
        assertThat(messageService.isDuplicate(null, UUID.randomUUID())).isFalse();
        assertThat(messageService.findByCorrelationId(null)).isEmpty();
        assertThat(requestService.findByCorrelationId(null)).isEmpty();
        assertThat(requestService.history(null)).isEmpty();
    }

    @Test
    void idempotencyEvaluatesNewReplayAndConflictAndRemembersSnapshot() throws Exception {
        String key = "idem-" + UUID.randomUUID();
        String hash = "a".repeat(64);
        ObjectNode snapshot = mapper.createObjectNode().put("accepted", true).put("requestRef", "REQ-1");
        Instant expiresAt = Instant.now().plusSeconds(86400);

        IdempotencyService.IdempotencyOutcome fresh = idempotencyService.evaluate("XBANK", key, hash);
        assertThat(fresh.replay()).isFalse();
        assertThat(fresh.record()).isNull();

        IdempotencyKey remembered = idempotencyService.remember(
                " xbank ", key, hash, 42L, snapshot, 202, expiresAt);
        assertThat(remembered.getId()).isNotNull();
        assertThat(remembered.getPartnerCode()).isEqualTo("XBANK");
        assertThat(remembered.getIdempotencyKey()).isEqualTo(key);
        assertThat(remembered.getRequestHash()).isEqualTo(hash);
        assertThat(remembered.getRequestId()).isEqualTo(42L);
        assertThat(remembered.getResponseStatus()).isEqualTo(202);
        assertThat(remembered.getResponseSnapshot()).isEqualTo(snapshot);
        assertThat(remembered.getExpiresAt()).isEqualTo(expiresAt);
        assertThat(remembered.getCreatedAt()).isNotNull();

        IdempotencyService.IdempotencyOutcome replay = idempotencyService.evaluate("XBANK", key, hash);
        assertThat(replay.replay()).isTrue();
        assertThat(replay.record().getId()).isEqualTo(remembered.getId());
        assertThat(replay.record().getResponseSnapshot().path("requestRef").asText()).isEqualTo("REQ-1");

        assertDuplicate(() -> idempotencyService.evaluate("XBANK", key, "b".repeat(64)));
        assertDuplicate(() -> idempotencyService.remember(
                "XBANK", key, "b".repeat(64), 99L, mapper.createObjectNode(), 500, null));

        IdempotencyKey sameAgain = idempotencyService.remember(
                "xbank", key, hash, 99L, mapper.createObjectNode().put("ignored", true), 500, null);
        assertThat(sameAgain.getId()).isEqualTo(remembered.getId());
        assertThat(sameAgain.getResponseSnapshot()).isEqualTo(snapshot);
        assertThat(sameAgain.getResponseStatus()).isEqualTo(202);

        assertThat(idempotencyService.find(" xbank ", key)).isPresent();
        assertThat(idempotencyService.find("XBANK", "missing-" + UUID.randomUUID())).isEmpty();
        assertThat(idempotencyService.find(null, key)).isEmpty();
        assertThat(idempotencyService.find("XBANK", null)).isEmpty();
    }

    @Test
    void idempotencyUniquenessIsPerPartnerAndKey() throws Exception {
        String key = "idem-" + UUID.randomUUID();
        String hash = "c".repeat(64);
        idempotencyService.remember("XBANK", key, hash, null, null, null, null);

        IdempotencyKey otherPartner = idempotencyService.remember(
                "OTHER_PARTNER", key, "d".repeat(64), null, null, null, null);
        assertThat(otherPartner.getPartnerCode()).isEqualTo("OTHER_PARTNER");

        IdempotencyKey duplicate = new IdempotencyKey(
                "XBANK", key, hash, null, null, null, Instant.now(), null);
        assertThatThrownBy(() -> idempotencyKeyRepository.saveAndFlush(duplicate))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private void assertDuplicate(ThrowingCall call) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(IntegrationException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(IntegrationErrorCode.DUPLICATE_REQUEST);
                    assertThat(ex.getCode().httpStatus()).isEqualTo(409);
                    assertThat(ex.isRetryable()).isFalse();
                    assertThat(ex.getDetails())
                            .anySatisfy(detail -> assertThat(detail.field())
                                    .isEqualTo("header.idempotencyKey"));
                });
    }

    private ObjectNode payload() {
        ObjectNode node = mapper.createObjectNode();
        node.put("claimNumber", "CLM-2026-000123");
        node.put("amount", "12500.00");
        ObjectNode nested = node.putObject("nested");
        nested.put("flag", true);
        nested.putArray("tags").add("motor").add("survey");
        return node;
    }

    @FunctionalInterface
    private interface ThrowingCall {
        void run();
    }
}
