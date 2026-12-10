package com.staynest.api.controller;

import com.staynest.api.dto.response.AmenityResponse;
import com.staynest.api.dto.response.HostDashboardResponse;
import com.staynest.api.dto.response.UserResponse;
import com.staynest.api.service.AmenityService;
import com.staynest.api.service.HostDashboardService;
import com.staynest.api.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Standalone tests for the small Amenity, User and HostDashboard
 * controllers (previously 0 lines covered at the HTTP layer).
 */
class AmenityAndUserControllerTest extends StandaloneControllerTestSupport {

    private final AmenityService amenityService = Mockito.mock(AmenityService.class);
    private final UserService userService = Mockito.mock(UserService.class);
    private final HostDashboardService hostDashboardService = Mockito.mock(HostDashboardService.class);

    private MockMvc amenityMvc;
    private MockMvc userMvc;
    private MockMvc dashboardMvc;

    @BeforeEach
    void setUp() {
        amenityMvc = standalone(new AmenityController(amenityService));
        userMvc = standalone(new UserController(userService));
        dashboardMvc = standalone(new HostDashboardController(hostDashboardService));
    }

    @Test
    void listAmenitiesIsPublicAndMaps() throws Exception {
        when(amenityService.getAllAmenities()).thenReturn(List.of(
                AmenityResponse.builder().id(UUID.randomUUID()).name("WiFi").build()));

        amenityMvc.perform(get("/api/v1/amenities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].name").value("WiFi"));
    }

    @Test
    void addAmenityReturns201WithPrincipalId() throws Exception {
        when(amenityService.addAmenity(any(), eq(principal.getId()))).thenReturn(
                AmenityResponse.builder().name("Sauna").build());

        amenityMvc.perform(post("/api/v1/amenities").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Sauna\",\"icon\":\"sauna\",\"category\":\"Wellness\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.name").value("Sauna"));
    }

    @Test
    void getMyProfileUsesPrincipal() throws Exception {
        when(userService.getProfile(principal.getId())).thenReturn(
                UserResponse.builder().id(principal.getId()).firstName("Pat").build());

        userMvc.perform(get("/api/v1/users/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.firstName").value("Pat"));
    }

    @Test
    void updateMyProfileForwardsBodyAndPrincipal() throws Exception {
        when(userService.updateProfile(eq(principal.getId()), any())).thenReturn(
                UserResponse.builder().id(principal.getId()).firstName("Patricia").build());

        userMvc.perform(put("/api/v1/users/me").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"firstName\":\"Patricia\",\"lastName\":\"Principal\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.firstName").value("Patricia"));

        var captor = ArgumentCaptor.forClass(com.staynest.api.dto.request.UpdateProfileRequest.class);
        verify(userService).updateProfile(eq(principal.getId()), captor.capture());
        assertThat(captor.getValue().getFirstName()).isEqualTo("Patricia");
    }

    @Test
    void hostDashboardUsesPrincipalId() throws Exception {
        when(hostDashboardService.getDashboard(principal.getId())).thenReturn(HostDashboardResponse.builder()
                .activeListings(7).earningsThisMonthInr("1250.00").build());

        dashboardMvc.perform(get("/api/v1/host/dashboard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeListings").value(7))
                .andExpect(jsonPath("$.data.earningsThisMonthInr").value("1250.00"));
    }
}
