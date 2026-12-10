package com.staynest.api.controller;

import com.staynest.api.dto.response.PropertyAvailabilityResponse;
import com.staynest.api.dto.response.PropertyResponse;
import com.staynest.api.dto.response.PropertySummaryResponse;
import com.staynest.api.enums.AvailabilityBlockReason;
import com.staynest.api.enums.UserRole;
import com.staynest.api.service.PropertyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Standalone MockMvc tests for PropertyController (previously 0/40 lines
 * covered). Service layer is mocked; these pin routing, status codes,
 * request binding and principal-id forwarding.
 */
class PropertyControllerTest extends StandaloneControllerTestSupport {

    private final PropertyService propertyService = Mockito.mock(PropertyService.class);
    private MockMvc mockMvc;
    private final UUID propertyId = UUID.randomUUID();
    private final UUID blockId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        mockMvc = standalone(new PropertyController(propertyService));
    }

    private PropertyResponse propertyResponse() {
        return PropertyResponse.builder().id(propertyId).title("Sea Villa").city("Goa").build();
    }

    @Test
    void searchBindsFiltersAndPageable() throws Exception {
        var summary = PropertySummaryResponse.builder().id(propertyId).title("Sea Villa").build();
        when(propertyService.searchProperties(any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(summary), org.springframework.data.domain.PageRequest.of(1, 2), 3));

        mockMvc.perform(get("/api/v1/properties").param("city", "Goa").param("numGuests", "4")
                        .param("sortBy", "price_asc").param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.content[0].title").value("Sea Villa"))
                .andExpect(jsonPath("$.data.totalElements").value(3));

        var captor = ArgumentCaptor.forClass(com.staynest.api.dto.request.PropertySearchRequest.class);
        var pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
        verify(propertyService).searchProperties(captor.capture(), pageableCaptor.capture());
        assertThat(captor.getValue().getCity()).isEqualTo("Goa");
        assertThat(captor.getValue().getNumGuests()).isEqualTo(4);
        assertThat(captor.getValue().getSortBy()).isEqualTo("price_asc");
        assertThat(pageableCaptor.getValue().getPageNumber()).isEqualTo(1);
        assertThat(pageableCaptor.getValue().getPageSize()).isEqualTo(2);
    }

    @Test
    void getByIdAndAvailability() throws Exception {
        when(propertyService.getPropertyById(propertyId)).thenReturn(propertyResponse());
        mockMvc.perform(get("/api/v1/properties/{id}", propertyId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Sea Villa"));

        var block = PropertyAvailabilityResponse.builder()
                .id(blockId).startDate(LocalDate.of(2026, 8, 1)).endDate(LocalDate.of(2026, 8, 5))
                .reason(AvailabilityBlockReason.BLOCKED).build();
        when(propertyService.getAvailability(propertyId)).thenReturn(List.of(block));
        mockMvc.perform(get("/api/v1/properties/{id}/availability", propertyId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].reason").value("BLOCKED"));
    }

    @Test
    void createReturns201AndForwardsPrincipalId() throws Exception {
        when(propertyService.createListing(any(), eq(principal.getId()))).thenReturn(propertyResponse());

        mockMvc.perform(post("/api/v1/properties").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Sea Villa\",\"description\":\"Beachfront\",\"propertyType\":\"VILLA\","
                                + "\"addressLine1\":\"1 Beach Rd\",\"city\":\"Goa\",\"state\":\"GA\",\"country\":\"India\","
                                + "\"maxGuests\":4,\"bedrooms\":2,\"bathrooms\":2,\"beds\":3,\"basePricePerNight\":500000,"
                                + "\"bookingMode\":\"INSTANT_BOOK\",\"cancellationPolicy\":\"FLEXIBLE\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.title").value("Sea Villa"));
    }

    @Test
    void updateSubmitPhotosAmenitiesForwardIds() throws Exception {
        when(propertyService.updateListing(eq(propertyId), any(), eq(principal.getId()))).thenReturn(propertyResponse());
        mockMvc.perform(put("/api/v1/properties/{id}", propertyId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Renamed\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Property updated"));

        when(propertyService.submitForReview(propertyId, principal.getId())).thenReturn(propertyResponse());
        mockMvc.perform(patch("/api/v1/properties/{id}/submit", propertyId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Listing submitted for review"));

        when(propertyService.addPhotos(eq(propertyId), eq(List.of("https://img.example.com/a.jpg")), eq(principal.getId())))
                .thenReturn(propertyResponse());
        mockMvc.perform(patch("/api/v1/properties/{id}/photos", propertyId).contentType(MediaType.APPLICATION_JSON)
                        .content("[\"https://img.example.com/a.jpg\"]"))
                .andExpect(status().isOk());

        UUID amenityId = UUID.randomUUID();
        when(propertyService.updateAmenities(eq(propertyId), eq(Set.of(amenityId)), eq(principal.getId())))
                .thenReturn(propertyResponse());
        mockMvc.perform(patch("/api/v1/properties/{id}/amenities", propertyId).contentType(MediaType.APPLICATION_JSON)
                        .content("[\"" + amenityId + "\"]"))
                .andExpect(status().isOk());
    }

    @Test
    void myListingsUsesPrincipalAndPageable() throws Exception {
        when(propertyService.getMyListings(eq(principal.getId()), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(PropertySummaryResponse.builder().id(propertyId).build()),
                        org.springframework.data.domain.PageRequest.of(2, 5), 1));

        mockMvc.perform(get("/api/v1/properties/my-listings").param("page", "2").param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].id").value(propertyId.toString()));

        var captor = ArgumentCaptor.forClass(Pageable.class);
        verify(propertyService).getMyListings(eq(principal.getId()), captor.capture());
        assertThat(captor.getValue().getPageNumber()).isEqualTo(2);
        assertThat(captor.getValue().getPageSize()).isEqualTo(5);
    }

    @Test
    void blockAndUnblockAvailability() throws Exception {
        // @Future on startDate: keep these ahead of the run date.
        var block = PropertyAvailabilityResponse.builder()
                .id(blockId).startDate(LocalDate.of(2027, 1, 10)).endDate(LocalDate.of(2027, 1, 15))
                .reason(AvailabilityBlockReason.BLOCKED).build();
        when(propertyService.blockAvailability(eq(propertyId), any(), eq(principal.getId()))).thenReturn(block);

        mockMvc.perform(post("/api/v1/properties/{id}/availability/block", propertyId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"startDate\":\"2027-01-10\",\"endDate\":\"2027-01-15\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").value(blockId.toString()));

        mockMvc.perform(delete("/api/v1/properties/{id}/availability/{blockId}", propertyId, blockId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Dates unblocked"));
        verify(propertyService).unblockAvailability(propertyId, blockId, principal.getId());
    }

    @Test
    void deleteAsHostIsNotAdmin() throws Exception {
        principal = user(UserRole.HOST);

        mockMvc.perform(delete("/api/v1/properties/{id}", propertyId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Property deleted"));

        verify(propertyService).deleteProperty(propertyId, principal.getId(), false);
    }

    @Test
    void deleteAsSuperAdminIsAdmin() throws Exception {
        principal = user(UserRole.SUPER_ADMIN);

        mockMvc.perform(delete("/api/v1/properties/{id}", propertyId))
                .andExpect(status().isOk());

        verify(propertyService).deleteProperty(propertyId, principal.getId(), true);
    }
}
