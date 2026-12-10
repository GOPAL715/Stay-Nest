package com.staynest.api.controller;

import com.staynest.api.dto.response.NotificationResponse;
import com.staynest.api.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Standalone tests for NotificationController (previously 0/9 lines).
 */
class NotificationControllerTest extends StandaloneControllerTestSupport {

    private final NotificationService notificationService = Mockito.mock(NotificationService.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = standalone(new NotificationController(notificationService));
    }

    @Test
    void listNotificationsUsesPrincipalAndPageable() throws Exception {
        var notification = NotificationResponse.builder()
                .id(UUID.randomUUID()).title("Booking confirmed").isRead(false).build();
        when(notificationService.getNotificationsForUser(eq(principal.getId()), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(notification), PageRequest.of(0, 20), 1));

        mockMvc.perform(get("/api/v1/notifications"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].title").value("Booking confirmed"))
                .andExpect(jsonPath("$.data.content[0].read").value(false));

        verify(notificationService).getNotificationsForUser(eq(principal.getId()), eq(PageRequest.of(0, 20)));
    }

    @Test
    void unreadCountReturnsLong() throws Exception {
        when(notificationService.getUnreadCount(principal.getId())).thenReturn(4L);

        mockMvc.perform(get("/api/v1/notifications/unread-count"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(4));
    }

    @Test
    void markAsReadAndReadAllForwardPrincipal() throws Exception {
        UUID notificationId = UUID.randomUUID();

        mockMvc.perform(patch("/api/v1/notifications/{id}/read", notificationId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Notification marked as read"));
        verify(notificationService).markAsRead(notificationId, principal.getId());

        mockMvc.perform(patch("/api/v1/notifications/read-all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("All notifications marked as read"));
        verify(notificationService).markAllAsRead(principal.getId());
    }
}
