package com.insurance.insurancemgmt.integration.security;

import com.insurance.insurancemgmt.integration.config.Partner;
import com.insurance.insurancemgmt.integration.config.PartnerAuthType;
import com.insurance.insurancemgmt.integration.config.PartnerKey;
import com.insurance.insurancemgmt.integration.config.PartnerRegistry;
import com.insurance.insurancemgmt.integration.config.PartnerRepository;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PartnerRequestVerifierTest {

    private static final Instant NOW = Instant.parse("2026-12-30T10:15:30Z");
    private static final String KEY_ID = "xbank-2026-01";
    private static final String NEXT_KEY_ID = "xbank-2026-02";
    private static final String SECRET = "active-secret";
    private static final String NEXT_SECRET = "next-secret";
    private static final Duration WINDOW = Duration.ofSeconds(300);

    private final PartnerRepository repository = mock(PartnerRepository.class);
    private final PartnerHmacSigner signer = new PartnerHmacSigner();
    private MutableClock clock;
    private InMemoryPartnerReplayGuard replayGuard;
    private PartnerRequestVerifier verifier;
    private PartnerKey key;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(NOW);
        replayGuard = new InMemoryPartnerReplayGuard(clock, WINDOW, 100);

        com.insurance.insurancemgmt.integration.config.IntegrationProperties properties =
                new com.insurance.insurancemgmt.integration.config.IntegrationProperties();
        properties.setEnabled(true);
        properties.setPartners(List.of(new com.insurance.insurancemgmt.integration.config
                .IntegrationProperties.PartnerDefinition(
                "XBANK", "X Bank", true, "http://localhost:8090",
                2000, 5000, 1800, "1.0", PartnerAuthType.HMAC_SHA256,
                KEY_ID, NEXT_KEY_ID, SECRET, NEXT_SECRET)));
        properties.setResilience(new com.insurance.insurancemgmt.integration.config
                .IntegrationProperties.Resilience());

        Partner partner = partner("XBANK");
        partner.setActiveKeyId(KEY_ID);
        partner.setNextKeyId(NEXT_KEY_ID);
        when(repository.findByActiveKeyIdOrNextKeyId(KEY_ID, KEY_ID))
                .thenReturn(List.of(partner));

        PartnerRegistry registry = new PartnerRegistry(repository, properties);
        verifier = new PartnerRequestVerifier(registry, signer, replayGuard, clock, WINDOW);
        key = new PartnerKey(partner, KEY_ID, SECRET);
    }

    @Test
    void verifiesAValidSignedRequestAndReturnsPrincipal() {
        byte[] body = bytes("{\"hello\":\"world\"}");
        String timestamp = PartnerHmacSigner.formatTimestamp(NOW);
        String signature = signer.sign(SECRET, timestamp, body);

        PartnerRequestVerifier.VerifiedPartnerRequest result = verifier.verify(
                " " + KEY_ID + " ", timestamp, signature, body);

        assertThat(result.signature()).isEqualTo(signature);
        assertThat(result.principal().partnerCode()).isEqualTo("XBANK");
        assertThat(result.principal().keyId()).isEqualTo(KEY_ID);
        assertThat(result.principal().timestamp()).isEqualTo(NOW);
        assertThat(replayGuard.trackedCount()).isEqualTo(1);
    }

    @Test
    void acceptsTheNextRotationKeyWhenRegistryResolvesIt() {
        Partner partner = partner("XBANK");
        partner.setActiveKeyId(KEY_ID);
        partner.setNextKeyId(NEXT_KEY_ID);
        when(repository.findByActiveKeyIdOrNextKeyId(NEXT_KEY_ID, NEXT_KEY_ID))
                .thenReturn(List.of(partner));

        PartnerKey next = new PartnerKey(partner, NEXT_KEY_ID, NEXT_SECRET);
        byte[] body = bytes("{\"rotation\":true}");
        String timestamp = PartnerHmacSigner.formatTimestamp(NOW);
        String signature = signer.sign(NEXT_SECRET, timestamp, body);

        PartnerRequestVerifier.VerifiedPartnerRequest result = verifier.verify(
                NEXT_KEY_ID, timestamp, signature, body);

        assertThat(result.principal().keyId()).isEqualTo(NEXT_KEY_ID);
    }

    @Test
    void rejectsMissingUnknownDisabledAndUnusableKeysAsUnknownPartner() {
        when(repository.findByActiveKeyIdOrNextKeyId("disabled-key", "disabled-key"))
                .thenReturn(List.of());
        when(repository.findByActiveKeyIdOrNextKeyId("secretless-key", "secretless-key"))
                .thenReturn(List.of());
        byte[] body = bytes("{}");
        String timestamp = PartnerHmacSigner.formatTimestamp(NOW);
        String signature = signer.sign(SECRET, timestamp, body);

        for (String keyId : new String[]{null, "", "   ", "unknown-key", "disabled-key", "secretless-key"}) {
            assertFailure(() -> verifier.verify(keyId, timestamp, signature, body),
                    IntegrationErrorCode.UNKNOWN_PARTNER, 401, PartnerRequestVerifier.HEADER_KEY_ID);
        }
        // Key lookup wins over missing signature/timestamp headers.
        assertFailure(() -> verifier.verify("unknown-key", null, null, body),
                IntegrationErrorCode.UNKNOWN_PARTNER, 401, PartnerRequestVerifier.HEADER_KEY_ID);
    }

    @Test
    void rejectsMissingOrMalformedSignatureHeaders() {
        byte[] body = bytes("{\"a\":1}");
        String timestamp = PartnerHmacSigner.formatTimestamp(NOW);
        String signature = signer.sign(SECRET, timestamp, body);

        for (String badSignature : new String[]{null, "", "   ", "v1=deadbeef", "v2=" + signature.substring(3)}) {
            assertFailure(() -> verifier.verify(KEY_ID, timestamp, badSignature, body),
                    IntegrationErrorCode.SIGNATURE_INVALID, 401, PartnerRequestVerifier.HEADER_SIGNATURE);
        }
        assertFailure(() -> verifier.verify(KEY_ID, null, signature, body),
                IntegrationErrorCode.SIGNATURE_INVALID, 401, PartnerRequestVerifier.HEADER_SIGNATURE);
        assertFailure(() -> verifier.verify(KEY_ID, "   ", signature, body),
                IntegrationErrorCode.SIGNATURE_INVALID, 401, PartnerRequestVerifier.HEADER_SIGNATURE);
        assertFailure(() -> verifier.verify(KEY_ID, timestamp, signature, bytes("{}")),
                IntegrationErrorCode.SIGNATURE_INVALID, 401, PartnerRequestVerifier.HEADER_SIGNATURE);
        assertThat(replayGuard.trackedCount()).isZero();
    }

    @Test
    void doesNotConsumeReplaySlotForARequestWithABadSignature() {
        byte[] body = bytes("{\"a\":1}");
        String timestamp = PartnerHmacSigner.formatTimestamp(NOW);
        String signature = signer.sign(SECRET, timestamp, body);
        String tampered = signature.substring(0, signature.length() - 1)
                + (signature.endsWith("0") ? "1" : "0");

        assertFailure(() -> verifier.verify(KEY_ID, timestamp, tampered, body),
                IntegrationErrorCode.SIGNATURE_INVALID, 401, PartnerRequestVerifier.HEADER_SIGNATURE);

        assertThat(verifier.verify(KEY_ID, timestamp, signature, body).principal().keyId())
                .isEqualTo(KEY_ID);
    }

    @Test
    void verifiesSignatureBeforeInterpretingMalformedTimestamp() {
        byte[] body = bytes("{\"a\":1}");
        String malformed = "not-a-timestamp";
        String signature = signer.sign(SECRET, malformed, body);

        assertFailure(() -> verifier.verify(KEY_ID, malformed, signature, body),
                IntegrationErrorCode.TIMESTAMP_SKEW, 401, PartnerRequestVerifier.HEADER_TIMESTAMP);
    }

    @Test
    void rejectsMalformedTimestampsAfterSignatureVerification() {
        byte[] body = bytes("{\"a\":1}");
        for (String timestamp : new String[]{
                "2026-12-30T10:15:30+00:00",
                "2026-12-30T10:15:30.1234Z",
                "2026-12-30 10:15:30Z",
                "2026-13-40T25:61:61Z"}) {
            String signature = signer.sign(SECRET, timestamp, body);
            assertFailure(() -> verifier.verify(KEY_ID, timestamp, signature, body),
                    IntegrationErrorCode.TIMESTAMP_SKEW, 401, PartnerRequestVerifier.HEADER_TIMESTAMP);
        }
    }

    @Test
    void enforcesInclusiveTimestampWindowBoundaries() {
        String futureAtBoundary = PartnerHmacSigner.formatTimestamp(NOW.plus(WINDOW));
        byte[] futureBody = bytes("{\"boundary\":\"future\"}");
        assertThat(verifier.verify(KEY_ID, futureAtBoundary,
                signer.sign(SECRET, futureAtBoundary, futureBody), futureBody).principal().timestamp())
                .isEqualTo(NOW.plus(WINDOW));

        String pastAtBoundary = PartnerHmacSigner.formatTimestamp(NOW.minus(WINDOW));
        byte[] pastBody = bytes("{\"boundary\":\"past\"}");
        assertThat(verifier.verify(KEY_ID, pastAtBoundary,
                signer.sign(SECRET, pastAtBoundary, pastBody), pastBody).principal().timestamp())
                .isEqualTo(NOW.minus(WINDOW));

        String futureTooFar = PartnerHmacSigner.formatTimestamp(NOW.plus(WINDOW).plusMillis(1));
        byte[] futureBadBody = bytes("{\"boundary\":\"future-bad\"}");
        String futureBadSig = signer.sign(SECRET, futureTooFar, futureBadBody);
        assertFailure(() -> verifier.verify(KEY_ID, futureTooFar, futureBadSig, futureBadBody),
                IntegrationErrorCode.TIMESTAMP_SKEW, 401, PartnerRequestVerifier.HEADER_TIMESTAMP);

        String pastTooFar = PartnerHmacSigner.formatTimestamp(NOW.minus(WINDOW).minusMillis(1));
        byte[] pastBadBody = bytes("{\"boundary\":\"past-bad\"}");
        String pastBadSig = signer.sign(SECRET, pastTooFar, pastBadBody);
        assertFailure(() -> verifier.verify(KEY_ID, pastTooFar, pastBadSig, pastBadBody),
                IntegrationErrorCode.TIMESTAMP_SKEW, 401, PartnerRequestVerifier.HEADER_TIMESTAMP);
    }

    @Test
    void rejectsReplayOfAnAlreadyAcceptedRequest() {
        byte[] body = bytes("{\"replay\":true}");
        String timestamp = PartnerHmacSigner.formatTimestamp(NOW);
        String signature = signer.sign(SECRET, timestamp, body);

        assertThat(verifier.verify(KEY_ID, timestamp, signature, body)).isNotNull();
        assertFailure(() -> verifier.verify(KEY_ID, timestamp, signature, body),
                IntegrationErrorCode.REPLAY_DETECTED, 401, PartnerRequestVerifier.HEADER_SIGNATURE);
    }

    @Test
    void rejectsInvalidConstructorArguments() {
        Partner partner = partner("XBANK");
        PartnerRegistry registry = new PartnerRegistry(repository,
                new com.insurance.insurancemgmt.integration.config.IntegrationProperties());

        assertThatThrownBy(() -> new PartnerRequestVerifier(null, signer, replayGuard, clock, WINDOW))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new PartnerRequestVerifier(registry, null, replayGuard, clock, WINDOW))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new PartnerRequestVerifier(registry, signer, null, clock, WINDOW))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new PartnerRequestVerifier(registry, signer, replayGuard, null, WINDOW))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new PartnerRequestVerifier(registry, signer, replayGuard, clock, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new PartnerRequestVerifier(registry, signer, replayGuard, clock, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PartnerRequestVerifier(registry, signer, replayGuard, clock, Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void assertFailure(ThrowingCall call, IntegrationErrorCode code,
                               int status, String detailField) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(IntegrationException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(code);
                    assertThat(ex.getCode().httpStatus()).isEqualTo(status);
                    assertThat(ex.isRetryable()).isFalse();
                    assertThat(ex.getDetails())
                            .anySatisfy(detail -> assertThat(detail.field()).isEqualTo(detailField));
                });
    }

    private Partner partner(String code) {
        Partner partner = new Partner();
        partner.setCode(code);
        partner.setName("X Bank");
        partner.setEnabled(true);
        partner.setBaseUrl("http://localhost:8090");
        partner.setAuthType(PartnerAuthType.HMAC_SHA256);
        partner.setActiveKeyId(KEY_ID);
        return partner;
    }

    private byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @FunctionalInterface
    private interface ThrowingCall {
        void run();
    }
}
