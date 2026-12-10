package com.staynest.api.controller;

import com.staynest.api.dto.response.BookingResponse;
import com.staynest.api.dto.response.NotificationResponse;
import com.staynest.api.entity.User;
import com.staynest.api.enums.BookingStatus;
import com.staynest.api.service.BookingService;
import com.staynest.api.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Standalone tests for BookingController (previously 3/15 lines) and a
 * direct unit test for the STOMP NotificationWebSocketController, which
 * MockMvc cannot drive (it is a @MessageMapping, not HTTP).
 */
class BookingAndWebSocketControllerTest extends StandaloneControllerTestSupport {

    private final BookingService bookingService = Mockito.mock(BookingService.class);
    private final NotificationService notificationService = Mockito.mock(NotificationService.class);
    private MockMvc mockMvc;

    private final UUID bookingId = UUID.randomUUID();
    private final UUID propertyId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        mockMvc = standalone(new BookingController(bookingService));
    }

    private BookingResponse booking(BookingStatus status) {
        return BookingResponse.builder().id(bookingId).propertyId(propertyId).status(status).build();
    }

    @Test
    void createReturns201() throws Exception {
        when(bookingService.createBooking(any(), eq(principal.getId()))).thenReturn(booking(BookingStatus.PENDING));

        mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"propertyId\":\"" + propertyId + "\",\"checkInDate\":\"2027-02-01\","
                                + "\"checkOutDate\":\"2027-02-03\",\"numGuests\":2}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("PENDING"));

        var captor = ArgumentCaptor.forClass(com.staynest.api.dto.request.CreateBookingRequest.class);
        verify(bookingService).createBooking(captor.capture(), eq(principal.getId()));
        assertThat(captor.getValue().getPropertyId()).isEqualTo(propertyId);
        assertThat(captor.getValue().getNumGuests()).isEqualTo(2);
    }

    @Test
    void myTripsAndHostBookingsForwardPrincipalAndPageable() throws Exception {
        when(bookingService.getMyTrips(eq(principal.getId()), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(booking(BookingStatus.COMPLETED)), PageRequest.of(0, 10), 1));
        mockMvc.perform(get("/api/v1/bookings/my-trips"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].status").value("COMPLETED"));

        when(bookingService.getHostBookings(eq(principal.getId()), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(booking(BookingStatus.PENDING)), PageRequest.of(0, 10), 1));
        mockMvc.perform(get("/api/v1/bookings/host-bookings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Host bookings retrieved"));
    }

    @Test
    void getConfirmCancel() throws Exception {
        when(bookingService.getBookingById(bookingId, principal.getId())).thenReturn(booking(BookingStatus.CONFIRMED));
        mockMvc.perform(get("/api/v1/bookings/{id}", bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"));

        when(bookingService.confirmBooking(bookingId, principal.getId())).thenReturn(booking(BookingStatus.CONFIRMED));
        mockMvc.perform(patch("/api/v1/bookings/{id}/confirm", bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Booking confirmed"));

        when(bookingService.cancelBooking(bookingId, principal.getId(), "Changed plans"))
                .thenReturn(booking(BookingStatus.CANCELLED));
        mockMvc.perform(patch("/api/v1/bookings/{id}/cancel", bookingId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Changed plans\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"));
    }

    @Test
    void websocketFetchReturnsFirstPageForPrincipal() {
        // Direct call: STOMP handler methods are plain Java methods from
        // the controller's perspective; @SendToUser routing is framework.
        var controller = new NotificationWebSocketController(notificationService);
        var notification = NotificationResponse.builder().title("Hi").build();
        var page = new PageImpl<>(List.of(notification), PageRequest.of(0, 20), 1);
        User user = principal;
        when(notificationService.getNotificationsForUser(user.getId(), PageRequest.of(0, 20))).thenReturn(page);

        var result = controller.fetchNotifications(user);

        assertThat(result.getContent()).extracting(NotificationResponse::getTitle).containsExactly("Hi");
        verify(notificationService).getNotificationsForUser(user.getId(), PageRequest.of(0, 20));
    }
}
