package com.staynest.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.staynest.api.entity.PaymentIdempotencyKey;
import com.staynest.api.entity.User;
import com.staynest.api.exception.BusinessRuleException;
import com.staynest.api.repository.PaymentIdempotencyKeyRepository;
import com.staynest.api.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * Durable Idempotency-Key support for payment operations.
 *
 * <h2>How the guarantee is provided</h2>
 * The unique constraint on {@code (user_id, operation, idempotency_key)} in the
 * database is the entire mechanism. A request first tries to INSERT its claim;
 * if a row already exists the insert fails with a constraint violation, which
 * is the signal that this key has been used before. There is no in-process
 * lock, map or {@code synchronized} block anywhere — those would not survive a
 * restart and would silently do nothing across two instances.
 *
 * <p>Scoping the key to the user and the operation means two different guests
 * can independently use the string {@code "abc"}, and a guest using
 * {@code "abc"} for an order cannot collide with their own refund using it.
 *
 * <h2>Why a reused key with a different body is an error</h2>
 * Replaying the previous response for a materially different request would
 * return a result for something the client never asked for. The stored request
 * hash makes that detectable, and it is rejected rather than guessed at.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentIdempotencyService {

    /** Operation names, stored verbatim in the ledger. */
    public static final String OP_CREATE_ORDER = "CREATE_ORDER";
    public static final String OP_VERIFY_PAYMENT = "VERIFY_PAYMENT";
    public static final String OP_REFUND = "REFUND";

    private static final int MAX_KEY_LENGTH = 128;

    private final PaymentIdempotencyKeyRepository repository;
    private final UserRepository userRepository;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    /**
     * A previously stored result for this key, if any.
     *
     * @return empty when the key is new and the caller should proceed
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public Optional<IdempotentResult> findCompleted(UUID userId, String operation, String key) {
        if (key == null) {
            return Optional.empty();
        }
        return repository
                .findByUserIdAndOperationAndIdempotencyKey(userId, operation, bound(key))
                .filter(PaymentIdempotencyKey::isCompleted)
                .map(record -> new IdempotentResult(record.getResponseBody(), record.getRequestHash()));
    }

    /**
     * Claims a key for use.
     *
     * <p>The insert runs in its own transaction ({@code REQUIRES_NEW}) so the
     * claim survives even if the caller's business transaction later rolls back.
     * That matters: if a claim vanished on rollback, a retry after a failure
     * would be treated as brand new and could double-charge.
     *
     * @return false when the key is already claimed by an in-flight or
     *         completed request
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean claim(UUID userId, String operation, String key, String requestHash) {
        if (key == null) {
            return true; // no key supplied — nothing to deduplicate
        }
        String bounded = bound(key);

        // A native INSERT ... ON CONFLICT DO NOTHING is used deliberately.
        // Letting a unique-constraint violation surface as an exception would
        // ABORT the surrounding transaction in PostgreSQL, so the subsequent
        // read that distinguishes "same request replay" from "different request
        // reusing this key" could never run. ON CONFLICT does not abort.
        int inserted = jdbcTemplate.update(
                "INSERT INTO payment_idempotency_keys "
                        + "(id, user_id, operation, idempotency_key, request_hash, status, "
                        + " created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, 'IN_PROGRESS', now(), now()) "
                        + "ON CONFLICT (user_id, operation, idempotency_key) DO NOTHING",
                UUID.randomUUID(), userId, operation, bounded, requestHash);

        if (inserted == 1) {
            return true;
        }

        // The key already exists. If it is a DIFFERENT request the client has a
        // bug and must be told, rather than silently served the old result.
        repository.findByUserIdAndOperationAndIdempotencyKey(userId, operation, bounded)
                .ifPresent(existing -> assertSameRequest(existing, requestHash));
        log.debug("Idempotency key already claimed [op={}, key={}]", operation, bounded);
        return false;
    }

    /** Records the successful outcome so a replay can return it verbatim. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void complete(UUID userId, String operation, String key, String responseBody) {
        if (key == null) {
            return;
        }
        repository.findByUserIdAndOperationAndIdempotencyKey(userId, operation, bound(key))
                .ifPresent(record -> record.markCompleted(responseBody));
    }

    /**
     * Releases a claim after a failure so the client can legitimately retry.
     *
     * <p>Only safe when the operation provably did NOT reach the provider.
     * Once money may have moved the claim must stand and the duplicate must be
     * refused, because "it failed" is exactly when a retry is most likely to
     * double-charge.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void release(UUID userId, String operation, String key) {
        if (key == null) {
            return;
        }
        repository.findByUserIdAndOperationAndIdempotencyKey(userId, operation, bound(key))
                .ifPresent(repository::delete);
    }

    /** Stable SHA-256 of the canonical request, for key-reuse detection. */
    public String hashRequest(String canonicalRequest) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                    digest.digest(canonicalRequest.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("Unable to hash idempotent request", e);
        }
    }

    public String serialise(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to serialise idempotent response", e);
        }
    }

    public <T> T deserialise(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to deserialise idempotent response", e);
        }
    }

    private void assertSameRequest(PaymentIdempotencyKey existing, String requestHash) {
        if (!existing.getRequestHash().equals(requestHash)) {
            // The client reused a key for a different request. Returning the old
            // result would answer a question that was never asked.
            throw new BusinessRuleException(
                    "This Idempotency-Key was already used for a different request");
        }
    }

    /**
     * Truncates an over-long key rather than rejecting it, so a client that
     * prefixes a UUID is not broken by a length rule it cannot see. Two
     * distinct long keys sharing a 128-char prefix would collide, and the
     * request-hash check would then correctly reject the second.
     */
    private String bound(String key) {
        String trimmed = key.trim();
        if (trimmed.isEmpty()) {
            throw new BusinessRuleException("Idempotency-Key must not be blank");
        }
        return trimmed.length() <= MAX_KEY_LENGTH
                ? trimmed
                : trimmed.substring(0, MAX_KEY_LENGTH);
    }

    /** A previously stored response body plus the request hash it belongs to. */
    public record IdempotentResult(String responseBody, String requestHash) {}
}
