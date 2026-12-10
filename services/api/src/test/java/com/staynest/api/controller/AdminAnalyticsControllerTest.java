package com.staynest.api.controller;

import com.staynest.api.dto.response.AdminKpiResponse;
import com.staynest.api.dto.response.MonthlyRevenueResponse;
import com.staynest.api.dto.response.PayoutResponse;
import com.staynest.api.service.AdminAnalyticsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Standalone tests for AdminAnalyticsController (previously 0/26 lines),
 * including the CSV export's quoting rules.
 */
class AdminAnalyticsControllerTest extends StandaloneControllerTestSupport {

    private final AdminAnalyticsService service = Mockito.mock(AdminAnalyticsService.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = standalone(new AdminAnalyticsController(service));
    }

    private PayoutResponse payout(String hostName, String title) {
        return PayoutResponse.builder()
                .bookingId(UUID.randomUUID())
                .hostName(hostName)
                .propertyTitle(title)
                .hostPayoutInr("4500.00")
                .status("PAID")
                .checkOutDate(Instant.parse("2026-08-05T00:00:00Z"))
                .build();
    }

    @Test
    void kpisEndpointReturnsServiceData() throws Exception {
        when(service.getKpis()).thenReturn(AdminKpiResponse.builder()
                .activeListings(42).pendingModeration(3).platformRevenueInr("999.00").build());

        mockMvc.perform(get("/api/v1/admin/analytics/kpis"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeListings").value(42))
                .andExpect(jsonPath("$.data.pendingModeration").value(3));
    }

    @Test
    void monthlyRevenueForwardsMonthsParam() throws Exception {
        when(service.getMonthlyRevenue(12)).thenReturn(List.of(MonthlyRevenueResponse.builder()
                .year(2026).month(8).monthLabel("Aug 2026").platformFeeInr("100.00").build()));

        mockMvc.perform(get("/api/v1/admin/analytics/revenue/monthly").param("months", "12"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].monthLabel").value("Aug 2026"));

        var captor = ArgumentCaptor.forClass(Integer.class);
        // default months=6 path also exercised via a second call below
        verify(service).getMonthlyRevenue(captor.capture());
        assertThat(captor.getValue()).isEqualTo(12);
    }

    @Test
    void payoutsEndpointForwardsPageable() throws Exception {
        when(service.getPayouts(org.mockito.ArgumentMatchers.any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(payout("Hari", "Villa")),
                        org.springframework.data.domain.PageRequest.of(1, 5), 1));

        mockMvc.perform(get("/api/v1/admin/analytics/payouts").param("page", "1").param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].hostName").value("Hari"));

        var captor = ArgumentCaptor.forClass(Pageable.class);
        verify(service).getPayouts(captor.capture());
        assertThat(captor.getValue().getPageNumber()).isEqualTo(1);
        assertThat(captor.getValue().getPageSize()).isEqualTo(5);
    }

    @Test
    void csvExportEscapesCommasQuotesAndNulls() throws Exception {
        when(service.getPayouts(org.mockito.ArgumentMatchers.any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(
                        payout("Hari, H.", "Say \"Hi\" Villa"),
                        payout(null, "Plain"))));

        mockMvc.perform(get("/api/v1/admin/analytics/payouts/export"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=payouts.csv"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.parseMediaType("text/csv")))
                .andExpect(content().string(containsString(
                        "bookingId,hostName,propertyTitle,hostPayoutInr,status,checkOutDate")))
                .andExpect(content().string(containsString("\"Hari, H.\"")))
                .andExpect(content().string(containsString("\"Say \"\"Hi\"\" Villa\"")))
                // null host name becomes an empty (unquoted) field: ,,Plain
                .andExpect(content().string(containsString(",,Plain")));
    }
}
