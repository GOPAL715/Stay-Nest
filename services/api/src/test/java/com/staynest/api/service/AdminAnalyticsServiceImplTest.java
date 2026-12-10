package com.staynest.api.service;

import com.staynest.api.dto.response.AdminKpiResponse;
import com.staynest.api.enums.BookingStatus;
import com.staynest.api.enums.PropertyStatus;
import com.staynest.api.repository.BookingRepository;
import com.staynest.api.repository.PropertyRepository;
import com.staynest.api.service.impl.AdminAnalyticsServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AdminAnalyticsServiceImplTest {

    @Mock private PropertyRepository propertyRepository;
    @Mock private BookingRepository bookingRepository;

    @InjectMocks
    private AdminAnalyticsServiceImpl adminAnalyticsService;

    @Test
    void getKpis_returnsAggregatedMetrics() {
        given(propertyRepository.countByStatus(PropertyStatus.ACTIVE)).willReturn(42L);
        given(propertyRepository.countByStatus(PropertyStatus.PENDING)).willReturn(5L);
        given(bookingRepository.countByCreatedAtBetween(any(), any())).willReturn(18L);
        given(bookingRepository.sumPlatformFeeByStatusInAndCreatedAtBetween(
                eq(List.of(BookingStatus.CONFIRMED, BookingStatus.COMPLETED)), any(), any()))
                .willReturn(2500000L);

        AdminKpiResponse kpis = adminAnalyticsService.getKpis();

        assertThat(kpis.getActiveListings()).isEqualTo(42L);
        assertThat(kpis.getPendingModeration()).isEqualTo(5L);
        assertThat(kpis.getBookingsThisMonth()).isEqualTo(18L);
        assertThat(kpis.getPlatformRevenuePaise()).isEqualTo(2500000L);
        assertThat(kpis.getPlatformRevenueInr()).isEqualTo("25000.00");
    }

    @Test
    void getMonthlyRevenue_returnsRequestedMonths() {
        given(bookingRepository.sumPlatformFeeByStatusInAndCreatedAtBetween(anyList(), any(), any()))
                .willReturn(100000L);
        given(bookingRepository.countByCreatedAtBetween(any(), any())).willReturn(3L);

        assertThat(adminAnalyticsService.getMonthlyRevenue(3)).hasSize(3);
    }

    @Test
    void getPayouts_mapsHostPayoutAsTotalMinusFeeAndTaxes() {
        var host = com.staynest.api.entity.User.builder()
                .firstName("Hari").lastName("Host").build();
        host.setId(java.util.UUID.randomUUID());
        var property = com.staynest.api.entity.Property.builder().title("Sea Villa").build();
        var booking = com.staynest.api.entity.Booking.builder()
                .host(host)
                .property(property)
                .status(BookingStatus.COMPLETED)
                .totalAmount(1000000L)
                .platformFee(100000L)
                .taxes(180000L)
                .checkOutDate(java.time.LocalDate.of(2026, 8, 5))
                .build();
        booking.setId(java.util.UUID.randomUUID());
        given(bookingRepository.findByStatusInOrderByCheckOutDateDesc(
                eq(List.of(BookingStatus.CONFIRMED, BookingStatus.COMPLETED)), any()))
                .willReturn(new org.springframework.data.domain.PageImpl<>(List.of(booking)));

        var result = adminAnalyticsService.getPayouts(
                org.springframework.data.domain.PageRequest.of(0, 20));

        assertThat(result.getContent()).hasSize(1);
        var payout = result.getContent().get(0);
        assertThat(payout.getBookingId()).isEqualTo(booking.getId());
        assertThat(payout.getHostId()).isEqualTo(host.getId());
        assertThat(payout.getHostName()).isEqualTo("Hari Host");
        assertThat(payout.getPropertyTitle()).isEqualTo("Sea Villa");
        assertThat(payout.getHostPayoutPaise()).isEqualTo(720000L);
        assertThat(payout.getHostPayoutInr()).isEqualTo("7200.00");
        assertThat(payout.getStatus()).isEqualTo("COMPLETED");
        assertThat(payout.getCheckOutDate()).isEqualTo(
                java.time.LocalDate.of(2026, 8, 5).atStartOfDay().toInstant(java.time.ZoneOffset.UTC));
        verify(bookingRepository).findByStatusInOrderByCheckOutDateDesc(anyList(), any());
    }

    @Test
    void getPayouts_emptyWhenNoPaidBookings() {
        given(bookingRepository.findByStatusInOrderByCheckOutDateDesc(anyList(), any()))
                .willReturn(new org.springframework.data.domain.PageImpl<>(List.of()));

        assertThat(adminAnalyticsService.getPayouts(
                org.springframework.data.domain.PageRequest.of(0, 20)).getContent()).isEmpty();
    }
}
