package com.insurance.insurancemgmt.integration.security;

import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LambdaRequestVerifierTest {

    private static final Instant NOW = Instant.parse("2026-12-30T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String KEY_ID = "lambda-key";
    private static final String SECRET = "lambda-secret";
    private static final byte[] BODY = "{\"hello\":\"world\"}".getBytes(StandardCharsets.UTF_8);

    private final PartnerHmacSigner signer = new PartnerHmacSigner();

    @Test
    void acceptsAValidFreshSignature() {
        LambdaRequestVerifier verifier = verifier(KEY_ID, SECRET);
        String timestamp = PartnerHmacSigner.formatTimestamp(NOW);
        String signature = signer.sign(SECRET, timestamp, BODY);

        verifier.verify(KEY_ID, timestamp, signature, BODY);
        assertThat(verifier.isConfigured()).isTrue();
    }

    @Test
    void failsClosedWhenServiceCredentialIsNotConfigured() {
        LambdaRequestVerifier verifier = verifier("", "");
        String timestamp = PartnerHmacSigner.formatTimestamp(NOW);
        String signature = signer.sign(SECRET, timestamp, BODY);

        assertThat(verifier.isConfigured()).isFalse();
        assertCode(() -> verifier.verify(KEY_ID, timestamp, signature, BODY),
                IntegrationErrorCode.SIGNATURE_INVALID);
    }

    @Test
    void rejectsUnknownKeyIdMissingHeadersAndBadSignature() {
        LambdaRequestVerifier verifier = verifier(KEY_ID, SECRET);
        String timestamp = PartnerHmacSigner.formatTimestamp(NOW);
        String valid = signer.sign(SECRET, timestamp, BODY);

        assertCode(() -> verifier.verify("other-key", timestamp, valid, BODY),
                IntegrationErrorCode.SIGNATURE_INVALID);
        assertCode(() -> verifier.verify(KEY_ID, null, valid, BODY),
                IntegrationErrorCode.SIGNATURE_INVALID);
        assertCode(() -> verifier.verify(KEY_ID, timestamp, null, BODY),
                IntegrationErrorCode.SIGNATURE_INVALID);
        assertCode(() -> verifier.verify(KEY_ID, timestamp, "v1=deadbeef", BODY),
                IntegrationErrorCode.SIGNATURE_INVALID);
        assertCode(() -> verifier.verify(KEY_ID, timestamp, valid,
                        "{\"hello\":\"tampered\"}".getBytes(StandardCharsets.UTF_8)),
                IntegrationErrorCode.SIGNATURE_INVALID);
    }

    @Test
    void rejectsStaleFutureAndMalformedTimestampsAfterSignatureCheck() {
        LambdaRequestVerifier verifier = verifier(KEY_ID, SECRET);

        String stale = PartnerHmacSigner.formatTimestamp(NOW.minusSeconds(301));
        assertCode(() -> verifier.verify(KEY_ID, stale, signer.sign(SECRET, stale, BODY), BODY),
                IntegrationErrorCode.TIMESTAMP_SKEW);

        String future = PartnerHmacSigner.formatTimestamp(NOW.plusSeconds(301));
        assertCode(() -> verifier.verify(KEY_ID, future, signer.sign(SECRET, future, BODY), BODY),
                IntegrationErrorCode.TIMESTAMP_SKEW);

        String malformed = "2026-12-30T10:00:00+00:00";
        assertCode(() -> verifier.verify(KEY_ID, malformed,
                        signer.sign(SECRET, malformed, BODY), BODY),
                IntegrationErrorCode.TIMESTAMP_SKEW);
    }

    @Test
    void rejectsAnExactSignatureReplay() {
        LambdaRequestVerifier verifier = verifier(KEY_ID, SECRET);
        String timestamp = PartnerHmacSigner.formatTimestamp(NOW);
        String signature = signer.sign(SECRET, timestamp, BODY);

        verifier.verify(KEY_ID, timestamp, signature, BODY);

        assertCode(() -> verifier.verify(KEY_ID, timestamp, signature, BODY),
                IntegrationErrorCode.REPLAY_DETECTED);
    }

    private LambdaRequestVerifier verifier(String keyId, String secret) {
        return new LambdaRequestVerifier(signer,
                new InMemoryPartnerReplayGuard(CLOCK, Duration.ofSeconds(300)),
                CLOCK, Duration.ofSeconds(300), keyId, secret);
    }

    private static void assertCode(Runnable action, IntegrationErrorCode code) {
        assertThatThrownBy(action::run)
                .isInstanceOf(IntegrationException.class)
                .satisfies(ex -> assertThat(((IntegrationException) ex).getCode()).isEqualTo(code));
    }
}
