package com.staynest.api.controller;

import com.staynest.api.dto.response.BookingResponse;
import com.staynest.api.dto.response.PlatformConfigResponse;
import com.staynest.api.dto.response.PropertyResponse;
import com.staynest.api.dto.response.PropertySummaryResponse;
import com.staynest.api.dto.response.UserResponse;
import com.staynest.api.enums.PropertyStatus;
import com.staynest.api.enums.UserRole;
import com.staynest.api.enums.UserStatus;
import com.staynest.api.service.AdminListingService;
import com.staynest.api.service.AdminUserService;
import com.staynest.api.service.BookingService;
import com.staynest.api.service.PlatformConfigService;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Standalone tests for the four admin controllers (previously 0 lines
 * covered at HTTP layer): routing, status codes, pageable construction
 * and principal forwarding. Role enforcement (@PreAuthorize) is covered
 * by the full-context ITs, not standalone setup.
 */
class AdminControllersTest extends StandaloneControllerTestSupport {

    private final AdminListingService listingService = Mockito.mock(AdminListingService.class);
    private final AdminUserService userService = Mockito.mock(AdminUserService.class);
    private final BookingService bookingService = Mockito.mock(BookingService.class);
    private final PlatformConfigService configService = Mockito.mock(PlatformConfigService.class);

    private MockMvc listingMvc;
    private MockMvc userMvc;
    private MockMvc bookingMvc;
    private MockMvc configMvc;

    private final UUID propertyId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID bookingId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        listingMvc = standalone(new AdminListingController(listingService));
        userMvc = standalone(new AdminUserController(userService));
        bookingMvc = standalone(new AdminBookingController(bookingService));
        configMvc = standalone(new AdminPlatformConfigController(configService));
    }

    @Test
    void listingsByStatusAndPendingForwardStatusAndPageable() throws Exception {
        var summary = PropertySummaryResponse.builder().id(propertyId).title("Villa").build();
        when(listingService.getListingsByStatus(eq(PropertyStatus.SUSPENDED), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(summary), PageRequest.of(0, 20), 1));
        when(listingService.getListingsByStatus(eq(PropertyStatus.PENDING), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(summary), PageRequest.of(0, 20), 1));

        listingMvc.perform(get("/api/v1/admin/listings").param("status", "SUSPENDED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("SUSPENDED listings retrieved"))
                .andExpect(jsonPath("$.data.content[0].title").value("Villa"));

        listingMvc.perform(get("/api/v1/admin/listings/pending"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Pending listings retrieved"));
        verify(listingService).getListingsByStatus(eq(PropertyStatus.PENDING),
                eq(PageRequest.of(0, 20)));
    }

    @Test
    void listingModerationActionsForwardPrincipalAndReason() throws Exception {
        var approved = PropertyResponse.builder().id(propertyId).status(PropertyStatus.ACTIVE).build();
        when(listingService.approveListing(propertyId, principal.getId())).thenReturn(approved);
        listingMvc.perform(patch("/api/v1/admin/listings/{id}/approve", propertyId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));

        when(listingService.rejectListing(eq(propertyId), any(), eq(principal.getId()))).thenReturn(approved);
        listingMvc.perform(patch("/api/v1/admin/listings/{id}/reject", propertyId)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Bad photos\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Listing rejected"));

        when(listingService.requestChanges(eq(propertyId), any(), eq(principal.getId()))).thenReturn(approved);
        listingMvc.perform(patch("/api/v1/admin/listings/{id}/request-changes", propertyId)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Fix description\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Changes requested"));

        when(listingService.suspendListing(eq(propertyId), any(), eq(principal.getId()))).thenReturn(approved);
        listingMvc.perform(patch("/api/v1/admin/listings/{id}/suspend", propertyId)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Policy breach\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Listing suspended"));

        var captor = ArgumentCaptor.forClass(com.staynest.api.dto.request.ModerationActionRequest.class);
        verify(listingService).rejectListing(eq(propertyId), captor.capture(), eq(principal.getId()));
        assertThat(captor.getValue().getReason()).isEqualTo("Bad photos");
    }

    @Test
    void adminUserCrudAndUpdates() throws Exception {
        var created = UserResponse.builder().id(userId).email("newadmin@example.com").build();
        when(userService.createAdminUser(any(), eq(principal.getId()))).thenReturn(created);
        userMvc.perform(post("/api/v1/admin/users").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"firstName\":\"New\",\"lastName\":\"Admin\",\"email\":\"newadmin@example.com\","
                                + "\"password\":\"password123\",\"role\":\"PROPERTY_MANAGER\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.email").value("newadmin@example.com"));

        when(userService.listUsers(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(created), PageRequest.of(0, 20), 1));
        userMvc.perform(get("/api/v1/admin/users"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].email").value("newadmin@example.com"));

        when(userService.getUserById(userId)).thenReturn(created);
        userMvc.perform(get("/api/v1/admin/users/{id}", userId))
                .andExpect(status().isOk());

        var suspended = UserResponse.builder().id(userId).status(UserStatus.INACTIVE).build();
        when(userService.updateUserStatus(eq(userId), eq(UserStatus.INACTIVE), eq(principal.getId())))
                .thenReturn(suspended);
        userMvc.perform(patch("/api/v1/admin/users/{id}/status", userId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"INACTIVE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("INACTIVE"));

        when(userService.updateUserRole(eq(userId), eq(UserRole.HOST), eq(principal.getId()))).thenReturn(created);
        userMvc.perform(patch("/api/v1/admin/users/{id}/role", userId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"HOST\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("User role updated"));

        userMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/v1/admin/users/{id}", userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("User deleted"));
        verify(userService).softDeleteUser(userId, principal.getId());
    }

    @Test
    void adminBookingsListAndCancel() throws Exception {
        var booking = BookingResponse.builder().id(bookingId).build();
        when(bookingService.adminGetAllBookings(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(booking), PageRequest.of(0, 20), 1));
        bookingMvc.perform(get("/api/v1/admin/bookings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].id").value(bookingId.toString()));

        when(bookingService.adminCancelBooking(bookingId, "Guest request", principal.getId())).thenReturn(booking);
        bookingMvc.perform(patch("/api/v1/admin/bookings/{id}/cancel", bookingId)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Guest request\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Booking cancelled by admin"));
    }

    @Test
    void platformConfigListAndUpdate() throws Exception {
        when(configService.getAllConfig()).thenReturn(List.of(
                PlatformConfigResponse.builder().configKey("service_fee_percent").configValue("10").build()));
        configMvc.perform(get("/api/v1/admin/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].configKey").value("service_fee_percent"));

        when(configService.updateConfig(eq("service_fee_percent"), any(), eq(principal.getId())))
                .thenReturn(PlatformConfigResponse.builder().configKey("service_fee_percent").configValue("12").build());
        configMvc.perform(put("/api/v1/admin/config/{key}", "service_fee_percent")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"configValue\":\"12\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configValue").value("12"));
    }
}
