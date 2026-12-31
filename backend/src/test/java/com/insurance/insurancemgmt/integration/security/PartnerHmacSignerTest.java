package com.insurance.insurancemgmt.integration.security;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PartnerHmacSignerTest {

    private static final String SECRET = "test-secret";
    private static final String TIMESTAMP = "2026-12-30T10:15:30Z";
    private static final byte[] BODY = "{\"hello\":\"world\"}".getBytes(StandardCharsets.UTF_8);
    private static final String EXPECTED_BODY_HASH =
            "93a23971a914e5eacbf0a8d25154cda309c3c1c72fbb9914d47c60f3cb681588";
    private static final String EXPECTED_SIGNATURE =
            "v1=79f36f466bb5d2efa70c7805a8fea3583a66d339b2d315acf93d4a2cbaf8aaef";

    private final PartnerHmacSigner signer = new PartnerHmacSigner();

    @Test
    void matchesAnIndependentlyComputedVector() {
        assertThat(PartnerHmacSigner.stringToSign(TIMESTAMP, BODY))
                .isEqualTo(TIMESTAMP + "\n" + EXPECTED_BODY_HASH);
        assertThat(signer.sign(SECRET, TIMESTAMP, BODY)).isEqualTo(EXPECTED_SIGNATURE);
        assertThat(signer.verify(SECRET, TIMESTAMP, BODY, EXPECTED_SIGNATURE)).isTrue();
    }

    @Test
    void hashesRawBytesExactlyWithoutCanonicalisingJson() {
        byte[] compact = "{\"a\":1,\"b\":2}".getBytes(StandardCharsets.UTF_8);
        byte[] pretty = "{\n  \"a\": 1,\n  \"b\": 2\n}".getBytes(StandardCharsets.UTF_8);
        String signature = signer.sign(SECRET, TIMESTAMP, compact);

        assertThat(signer.verify(SECRET, TIMESTAMP, compact, signature)).isTrue();
        assertThat(signer.verify(SECRET, TIMESTAMP, pretty, signature)).isFalse();
    }

    @Test
    void rejectsTamperingAndMalformedSignatures() {
        String signature = signer.sign(SECRET, TIMESTAMP, BODY);

        assertThat(signer.verify(SECRET, "2026-12-30T10:15:31Z", BODY, signature)).isFalse();
        assertThat(signer.verify("other-secret", TIMESTAMP, BODY, signature)).isFalse();
        assertThat(signer.verify(SECRET, TIMESTAMP, "{}".getBytes(StandardCharsets.UTF_8), signature)).isFalse();
        assertThat(signer.verify(SECRET, TIMESTAMP, BODY, signature.toUpperCase())).isFalse();
        assertThat(signer.verify(SECRET, TIMESTAMP, BODY, signature.substring(0, signature.length() - 1))).isFalse();
        assertThat(signer.verify(SECRET, TIMESTAMP, BODY, "v2=" + signature.substring(3))).isFalse();
        assertThat(signer.verify(SECRET, TIMESTAMP, BODY, null)).isFalse();
        assertThat(signer.verify(SECRET, TIMESTAMP, BODY, "")).isFalse();
        assertThat(signer.verify(null, TIMESTAMP, BODY, signature)).isFalse();
        assertThat(signer.verify("  ", TIMESTAMP, BODY, signature)).isFalse();
        assertThat(signer.verify(SECRET, null, BODY, signature)).isFalse();
        assertThat(signer.verify(SECRET, TIMESTAMP, null, signature)).isFalse();
    }

    @Test
    void signRejectsBlankSecretAndHandlesEmptyBody() {
        assertThatThrownBy(() -> signer.sign(" ", TIMESTAMP, BODY))
                .isInstanceOf(IllegalArgumentException.class);
        byte[] empty = new byte[0];
        String signature = signer.sign(SECRET, TIMESTAMP, empty);
        assertThat(signature).startsWith("v1=").hasSize(67);
        assertThat(signer.verify(SECRET, TIMESTAMP, empty, signature)).isTrue();
    }

    @Test
    void formatsUtcTimestampsForSigning() {
        assertThat(PartnerHmacSigner.formatTimestamp(Instant.parse("2026-12-30T10:15:30Z")))
                .isEqualTo("2026-12-30T10:15:30Z");
        assertThat(PartnerHmacSigner.formatTimestamp(Instant.parse("2026-12-30T10:15:30.123456Z")))
                .isEqualTo("2026-12-30T10:15:30.123Z");
    }
}
