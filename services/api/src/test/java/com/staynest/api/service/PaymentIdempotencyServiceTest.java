package com.staynest.api.service;

import com.staynest.api.entity.PaymentIdempotencyKey;
import com.staynest.api.exception.BusinessRuleException;
import com.staynest.api.repository.PaymentIdempotencyKeyRepository;
import com.staynest.api.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for PaymentIdempotencyService's claim/complete/release state
 * machine with mocked persistence. The insert uses ON CONFLICT DO NOTHING,
 * so the tests stub JdbcTemplate's affected-row count (1 = claimed,
 * 0 = conflict) and drive the same-request vs different-request branch
 * through the repository read that follows a conflict. Full durability
 * (restart survival) is covered by the embedded-Postgres ITs.
 */
class PaymentIdempotencyServiceTest {

    private final PaymentIdempotencyKeyRepository repository = Mockito.mock(PaymentIdempotencyKeyRepository.class);
    private final UserRepository userRepository = Mockito.mock(UserRepository.class);
    private final JdbcTemplate jdbcTemplate = Mockito.mock(JdbcTemplate.class);
    private final tools.jackson.databind.ObjectMapper objectMapper = new tools.jackson.databind.ObjectMapper();

    private PaymentIdempotencyService service;
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        Mockito.clearInvocations(jdbcTemplate, repository);
        service = new PaymentIdempotencyService(repository, userRepository, jdbcTemplate, objectMapper);
    }

    private PaymentIdempotencyKey record(PaymentIdempotencyKey.IdempotencyStatus status, String hash) {
        PaymentIdempotencyKey key = PaymentIdempotencyKey.builder()
                .operation(PaymentIdempotencyService.OP_CREATE_ORDER)
                .idempotencyKey("key-1")
                .requestHash(hash)
                .status(status)
                .responseBody("{\"ok\":true}")
                .build();
        key.setId(UUID.randomUUID());
        return key;
    }

    @Test
    void findCompleted_nullKeyIsEmptyAndTouchesNothing() {
        assertThat(service.findCompleted(userId, PaymentIdempotencyService.OP_CREATE_ORDER, null)).isEmpty();
        verify(repository, never()).findByUserIdAndOperationAndIdempotencyKey(any(), any(), any());
    }

    @Test
    void findCompleted_completedRecordReturnsStoredResult() {
        when(repository.findByUserIdAndOperationAndIdempotencyKey(userId, "CREATE_ORDER", "key-1"))
                .thenReturn(Optional.of(record(PaymentIdempotencyKey.IdempotencyStatus.COMPLETED, "hash-1")));

        var result = service.findCompleted(userId, "CREATE_ORDER", "key-1");

        assertThat(result).isPresent();
        assertThat(result.get().responseBody()).isEqualTo("{\"ok\":true}");
        assertThat(result.get().requestHash()).isEqualTo("hash-1");
    }

    @Test
    void findCompleted_inProgressOrMissingRecordIsEmpty() {
        when(repository.findByUserIdAndOperationAndIdempotencyKey(userId, "CREATE_ORDER", "key-1"))
                .thenReturn(Optional.of(record(PaymentIdempotencyKey.IdempotencyStatus.IN_PROGRESS, "hash-1")));
        assertThat(service.findCompleted(userId, "CREATE_ORDER", "key-1")).isEmpty();

        when(repository.findByUserIdAndOperationAndIdempotencyKey(userId, "CREATE_ORDER", "nope"))
                .thenReturn(Optional.empty());
        assertThat(service.findCompleted(userId, "CREATE_ORDER", "nope")).isEmpty();
    }

    @Test
    void findCompleted_blankAndOverLongKeysAreBounded() {
        assertThrows(BusinessRuleException.class,
                () -> service.findCompleted(userId, "CREATE_ORDER", "   "));

        String longKey = "k".repeat(200);
        when(repository.findByUserIdAndOperationAndIdempotencyKey(userId, "CREATE_ORDER", longKey.substring(0, 128)))
                .thenReturn(Optional.empty());
        service.findCompleted(userId, "CREATE_ORDER", longKey);

        verify(repository).findByUserIdAndOperationAndIdempotencyKey(userId, "CREATE_ORDER", "k".repeat(128));
    }

    @Test
    void claim_nullKeyAlwaysAllowed() {
        assertThat(service.claim(userId, "CREATE_ORDER", null, "hash")).isTrue();
        verify(jdbcTemplate, never()).update(any(String.class), any(Object[].class));
    }

    @Test
    void claim_freshInsertReturnsTrue() {
        when(jdbcTemplate.update(any(String.class), any(), any(), any(), any(), any())).thenReturn(1);

        assertThat(service.claim(userId, "CREATE_ORDER", "key-1", "hash-1")).isTrue();
    }

    @Test
    void claim_conflictWithSameHashReturnsFalse() {
        when(jdbcTemplate.update(any(String.class), any(), any(), any(), any(), any())).thenReturn(0);
        when(repository.findByUserIdAndOperationAndIdempotencyKey(userId, "CREATE_ORDER", "key-1"))
                .thenReturn(Optional.of(record(PaymentIdempotencyKey.IdempotencyStatus.IN_PROGRESS, "hash-1")));

        assertThat(service.claim(userId, "CREATE_ORDER", "key-1", "hash-1")).isFalse();
    }

    @Test
    void claim_conflictWithDifferentHashRejected() {
        when(jdbcTemplate.update(any(String.class), any(), any(), any(), any(), any())).thenReturn(0);
        when(repository.findByUserIdAndOperationAndIdempotencyKey(userId, "CREATE_ORDER", "key-1"))
                .thenReturn(Optional.of(record(PaymentIdempotencyKey.IdempotencyStatus.IN_PROGRESS, "other-hash")));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> service.claim(userId, "CREATE_ORDER", "key-1", "hash-1"));
        assertThat(ex.getMessage()).contains("different request");
    }

    @Test
    void completeMarksRecordCompleted() {
        var existing = record(PaymentIdempotencyKey.IdempotencyStatus.IN_PROGRESS, "hash-1");
        when(repository.findByUserIdAndOperationAndIdempotencyKey(userId, "CREATE_ORDER", "key-1"))
                .thenReturn(Optional.of(existing));

        service.complete(userId, "CREATE_ORDER", "key-1", "{\"done\":true}");

        assertThat(existing.isCompleted()).isTrue();
        assertThat(existing.getResponseBody()).isEqualTo("{\"done\":true}");
    }

    @Test
    void completeAndRelease_nullKeyAreNoOps() {
        service.complete(userId, "CREATE_ORDER", null, "{}");
        service.release(userId, "CREATE_ORDER", null);

        verify(repository, never()).findByUserIdAndOperationAndIdempotencyKey(any(), any(), any());
        verify(repository, never()).delete(any());
    }

    @Test
    void releaseDeletesClaimedRecord() {
        var existing = record(PaymentIdempotencyKey.IdempotencyStatus.IN_PROGRESS, "hash-1");
        when(repository.findByUserIdAndOperationAndIdempotencyKey(userId, "CREATE_ORDER", "key-1"))
                .thenReturn(Optional.of(existing));

        service.release(userId, "CREATE_ORDER", "key-1");

        verify(repository).delete(existing);
    }

    @Test
    void hashRequestIsDeterministicAndInputSensitive() {
        String first = service.hashRequest("booking:42:amount:1000");
        String second = service.hashRequest("booking:42:amount:1000");
        String different = service.hashRequest("booking:42:amount:1001");

        assertThat(first).isEqualTo(second).hasSize(64);
        assertThat(first).isNotEqualTo(different);
    }

    @Test
    void serialiseAndDeserialiseRoundTrip() {
        String json = service.serialise(Map.of("status", "PAID", "amount", 100));

        assertThat(json).contains("\"PAID\"");
        @SuppressWarnings("unchecked")
        Map<String, Object> restored = service.deserialise(json, Map.class);
        assertThat(restored).containsEntry("status", "PAID");
    }

    @Test
    void deserialiseInvalidJsonFailsLoudly() {
        assertThrows(IllegalStateException.class, () -> service.deserialise("{not json", Map.class));
    }

    @Test
    void serialiseFailureFailsLoudly() {
        tools.jackson.databind.ObjectMapper failing = Mockito.mock(tools.jackson.databind.ObjectMapper.class);
        Mockito.when(failing.writeValueAsString(org.mockito.ArgumentMatchers.any(Object.class)))
                .thenThrow(new RuntimeException("boom"));
        var failingService = new PaymentIdempotencyService(repository, userRepository, jdbcTemplate, failing);

        assertThrows(IllegalStateException.class, () -> failingService.serialise(Map.of("a", 1)));
    }
}
