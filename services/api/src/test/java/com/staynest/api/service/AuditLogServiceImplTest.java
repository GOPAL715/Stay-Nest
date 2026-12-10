package com.staynest.api.service;

import com.staynest.api.entity.AuditLog;
import com.staynest.api.entity.User;
import com.staynest.api.repository.AuditLogRepository;
import com.staynest.api.repository.UserRepository;
import com.staynest.api.service.impl.AuditLogServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AuditLogServiceImpl had no tests (JaCoCo: 15/16 lines missed). Key
 * behaviours: the actor is resolved when an id is given, tolerated as
 * null when the id is null or unknown (system actions still get logged),
 * and before/after snapshots are stored verbatim.
 */
@ExtendWith(MockitoExtension.class)
class AuditLogServiceImplTest {

    @Mock private AuditLogRepository auditLogRepository;
    @Mock private UserRepository userRepository;

    @InjectMocks
    private AuditLogServiceImpl service;

    @Test
    void recordsEntryWithResolvedActorAndSnapshots() {
        User actor = User.builder().email("admin@example.com").firstName("Adam").build();
        actor.setId(UUID.randomUUID());
        UUID entityId = UUID.randomUUID();
        when(userRepository.findById(actor.getId())).thenReturn(Optional.of(actor));

        service.record(actor.getId(), "LISTING_APPROVED", "Property", entityId,
                Map.of("status", "PENDING"), Map.of("status", "ACTIVE"), "203.0.113.7");

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(captor.capture());
        AuditLog entry = captor.getValue();
        assertThat(entry.getActor()).isEqualTo(actor);
        assertThat(entry.getAction()).isEqualTo("LISTING_APPROVED");
        assertThat(entry.getEntityType()).isEqualTo("Property");
        assertThat(entry.getEntityId()).isEqualTo(entityId);
        assertThat(entry.getBeforeState()).containsEntry("status", "PENDING");
        assertThat(entry.getAfterState()).containsEntry("status", "ACTIVE");
        assertThat(entry.getIpAddress()).isEqualTo("203.0.113.7");
    }

    @Test
    void nullActorIdSkipsUserLookupAndLogsSystemAction() {
        service.record(null, "BOOTSTRAP", "System", null, null, Map.of("seeded", true), null);

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(captor.capture());
        assertThat(captor.getValue().getActor()).isNull();
        assertThat(captor.getValue().getEntityId()).isNull();
        verify(userRepository, never()).findById(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void unknownActorIdStillLogsWithNullActor() {
        UUID ghostId = UUID.randomUUID();
        when(userRepository.findById(ghostId)).thenReturn(Optional.empty());

        service.record(ghostId, "LOGIN", "User", ghostId, null, null, "127.0.0.1");

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(captor.capture());
        assertThat(captor.getValue().getActor()).isNull();
    }
}
