package com.insurance.insurancemgmt.integration.envelope;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PayloadHashTest {

    @Test
    void hashesKnownSha256TestVectors() {
        assertThat(PayloadHash.sha256Hex(new byte[0]))
                .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        assertThat(PayloadHash.sha256Hex("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(PayloadHash.sha256Hex("{\"hello\":\"world\"}"))
                .isEqualTo("93a23971a914e5eacbf0a8d25154cda309c3c1c72fbb9914d47c60f3cb681588");
    }

    @Test
    void usesUtf8ForStringInputAndRejectsNull() {
        assertThat(PayloadHash.sha256Hex("é"))
                .isEqualTo(PayloadHash.sha256Hex("é".getBytes(StandardCharsets.UTF_8)));
        assertThatThrownBy(() -> PayloadHash.sha256Hex((byte[]) null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> PayloadHash.sha256Hex((String) null))
                .isInstanceOf(NullPointerException.class);
    }
}
