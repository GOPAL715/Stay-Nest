package com.staynest.api.service;

import com.staynest.api.dto.response.NotificationResponse;
import com.staynest.api.service.impl.NotificationWebSocketServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.verify;

/**
 * NotificationWebSocketServiceImpl is best-effort by design: delivery
 * failures are logged and swallowed so a dead socket can never break the
 * request that produced the notification.
 */
@ExtendWith(MockitoExtension.class)
class NotificationWebSocketServiceImplTest {

    @Mock private SimpMessagingTemplate messagingTemplate;

    @InjectMocks
    private NotificationWebSocketServiceImpl service;

    @Test
    void pushesToUserQueueDestination() {
        UUID userId = UUID.randomUUID();
        NotificationResponse notification = NotificationResponse.builder().title("Booking confirmed").build();

        service.pushNotificationToUser(userId, notification);

        verify(messagingTemplate).convertAndSend("/user/" + userId + "/queue/notifications", notification);
    }

    @Test
    void messagingFailureIsSwallowed() {
        Mockito.doThrow(new RuntimeException("broker unavailable"))
                .when(messagingTemplate).convertAndSend(
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(Object.class));

        assertThatCode(() -> service.pushNotificationToUser(
                UUID.randomUUID(), NotificationResponse.builder().title("Hi").build()))
                .doesNotThrowAnyException();
    }
}
