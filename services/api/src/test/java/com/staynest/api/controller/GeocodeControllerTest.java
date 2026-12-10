package com.staynest.api.controller;

import com.staynest.api.dto.GeoCoordinates;
import com.staynest.api.service.GeocodingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Standalone tests for GeocodeController (previously 0/13 lines):
 * exact vs approximate messages, and the 422 mapping when the upstream
 * geocoder finds nothing.
 */
class GeocodeControllerTest extends StandaloneControllerTestSupport {

    private final GeocodingService geocodingService = Mockito.mock(GeocodingService.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = standalone(new GeocodeController(geocodingService));
    }

    @Test
    void exactMatchReturnsCoordinates() throws Exception {
        when(geocodingService.geocode(any())).thenReturn(Optional.of(
                new GeoCoordinates(new BigDecimal("15.4909"), new BigDecimal("73.8278"), "1 Beach Rd, Goa", false)));

        mockMvc.perform(get("/api/v1/geocode")
                        .param("addressLine1", " 1 Beach Rd ").param("city", "Goa")
                        .param("state", "GA").param("country", "India").param("postalCode", "403001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Address geocoded"))
                .andExpect(jsonPath("$.data.latitude").value(15.4909))
                .andExpect(jsonPath("$.data.approximate").value(false));

        var captor = ArgumentCaptor.forClass(com.staynest.api.dto.GeocodeAddress.class);
        verify(geocodingService).geocode(captor.capture());
        // GeocodeAddress.of trims: the service sees normalized fields.
        assertThat(captor.getValue().addressLine1()).isEqualTo("1 Beach Rd");
        assertThat(captor.getValue().city()).isEqualTo("Goa");
        assertThat(captor.getValue().postalCode()).isEqualTo("403001");
    }

    @Test
    void approximateMatchReturnsDragPinMessage() throws Exception {
        when(geocodingService.geocode(any())).thenReturn(Optional.of(
                new GeoCoordinates(new BigDecimal("15.2993"), new BigDecimal("74.1240"), "Goa, India", true)));

        mockMvc.perform(get("/api/v1/geocode")
                        .param("addressLine1", "Somewhere").param("city", "Goa")
                        .param("state", "GA").param("country", "India"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Drag the pin")))
                .andExpect(jsonPath("$.data.approximate").value(true));
    }

    @Test
    void noMatchMapsTo422() throws Exception {
        when(geocodingService.geocode(any())).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/v1/geocode")
                        .param("addressLine1", "Nowhere").param("city", "Atlantis")
                        .param("state", "XX").param("country", "Nowhereland"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Could not locate")));
    }
}
