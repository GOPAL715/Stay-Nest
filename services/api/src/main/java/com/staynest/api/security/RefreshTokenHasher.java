package com.staynest.api.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * Produces the stored representation of a refresh token.
 *
 * <h2>Why HMAC-SHA-256 rather than BCrypt or plain SHA-256</h2>
 * <ul>
 *   <li><b>Not plain SHA-256.</b> SHA-256 is a fast general-purpose hash. If an
 *       attacker obtains the database, fast hashes let them confirm a guessed
 *       token very cheaply. HMAC removes the attacker's ability to precompute
 *       anything without also possessing the server secret.</li>
 *   <li><b>Not BCrypt (the password KDF).</b> Refresh tokens are 256 bits of
 *       {@link java.security.SecureRandom}, not user-chosen low-entropy
 *       passwords. A slow KDF buys nothing against an already-infeasible search
 *       space, but would add deliberate latency to every authenticated request
 *       because the hash is computed on each refresh. Using the password
 *       encoder here would be cargo-culting rather than reasoning.</li>
 *   <li><b>HMAC-SHA-256</b> is constant-time-safe, keyed with {@code JWT_SECRET},
 *       and fast enough to run per-request.</li>
 * </ul>
 *
 * <p>The raw token is never persisted or logged — only this hash.
 */
@Component
public class RefreshTokenHasher {

    private static final String ALGORITHM = "HmacSHA256";

    private final byte[] key;

    public RefreshTokenHasher(@Value("${jwt.secret}") String jwtSecret) {
        // Derive a stable, adequately long key regardless of whether the
        // configured secret is Base64 or plain text (see JwtService.getSigningKey).
        this.key = normalise(jwtSecret);
    }

    /** @return 64-character lowercase hex digest of the raw token. */
    public String hash(String rawToken) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(key, ALGORITHM));
            byte[] digest = mac.doFinal(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to hash refresh token", e);
        }
    }

    /**
     * Constant-time comparison of a presented token against a stored hash.
     * Uses {@link MessageDigest#isEqual} to avoid timing side channels.
     */
    public boolean matches(String rawToken, String storedHash) {
        if (rawToken == null || storedHash == null) {
            return false;
        }
        return MessageDigest.isEqual(
                hash(rawToken).getBytes(StandardCharsets.UTF_8),
                storedHash.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] normalise(String secret) {
        byte[] base64Decoded = tryDecodeBase64(secret);
        // HMAC keys shorter than 32 bytes are rejected by the JDK; a short
        // development secret would otherwise throw at runtime.
        byte[] key = (base64Decoded != null && base64Decoded.length >= 32)
                ? base64Decoded
                : secret.getBytes(StandardCharsets.UTF_8);
        if (key.length < 32) {
            byte[] padded = new byte[32];
            System.arraycopy(key, 0, padded, 0, key.length);
            return padded;
        }
        return key;
    }

    private static byte[] tryDecodeBase64(String secret) {
        try {
            return java.util.Base64.getDecoder().decode(secret);
        } catch (IllegalArgumentException e) {
            return null; // plain-text development secret
        }
    }
}
