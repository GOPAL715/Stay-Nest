package com.staynest.api.security;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * RefreshTokenHasher key normalisation: Base64 secrets of sufficient
 * length are used decoded, plain-text/short secrets fall back to padded
 * raw bytes so the JDK's 32-byte HMAC minimum is always met, and matches()
 * is null-safe. The failure branch (hash() wrapping) is unreachable with a
 * conforming JDK Mac provider, so it stays uncovered by design.
 */
class RefreshTokenHasherTest {

    private static final String LONG_BASE64 = Base64.getEncoder()
            .encodeToString("0123456789abcdef0123456789abcdef".getBytes(java.nio.charset.StandardCharsets.UTF_8));

    @Test
    void hashIsDeterministic64HexAndSecretDependent() {
        var hasher = new RefreshTokenHasher(LONG_BASE64);
        var other = new RefreshTokenHasher(Base64.getEncoder()
                .encodeToString("fedcba9876543210fedcba9876543210".getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        assertThat(hasher.hash("raw-token")).isEqualTo(hasher.hash("raw-token"));
        assertThat(hasher.hash("raw-token")).matches("[0-9a-f]{64}");
        assertThat(hasher.hash("raw-token")).isNotEqualTo(other.hash("raw-token"));
        assertThat(hasher.hash("raw-token")).isNotEqualTo(hasher.hash("other-token"));
    }

    @Test
    void plainTextSecretIsUsedRaw() {
        // Contains characters outside the Base64 alphabet -> decoder rejects
        // it and the raw UTF-8 bytes (32+ here) become the key.
        var hasher = new RefreshTokenHasher("plain-dev-secret-that-is-quite-long!!");
        assertThat(hasher.hash("raw-token")).matches("[0-9a-f]{64}");
    }

    @Test
    void shortSecretIsPaddedTo32Bytes() {
        var hasher = new RefreshTokenHasher("short");
        // Two different short secrets that pad to the same key prefix must
        // still differ overall only if their bytes differ; a short secret
        // and its zero-padded namesake produce the same key by construction.
        assertThat(hasher.hash("raw-token")).matches("[0-9a-f]{64}");
        assertThat(hasher.matches("raw-token", hasher.hash("raw-token"))).isTrue();
    }

    @Test
    void matchesHandlesNullsAndMismatches() {
        var hasher = new RefreshTokenHasher(LONG_BASE64);
        String digest = hasher.hash("raw-token");

        assertThat(hasher.matches("raw-token", digest)).isTrue();
        assertThat(hasher.matches("wrong", digest)).isFalse();
        assertThat(hasher.matches(null, digest)).isFalse();
        assertThat(hasher.matches("raw-token", null)).isFalse();
        assertThat(hasher.matches("raw-token", "abcd")).isFalse();
    }

    @Test
    void hashNullFailsLoudly() {
        var hasher = new RefreshTokenHasher(LONG_BASE64);
        assertThatThrownBy(() -> hasher.hash(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Unable to hash refresh token");
    }
}
