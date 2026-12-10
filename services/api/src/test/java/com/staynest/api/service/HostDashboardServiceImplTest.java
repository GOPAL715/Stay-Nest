package com.staynest.api.service;

import com.staynest.api.dto.response.HostDashboardResponse;
import com.staynest.api.enums.BookingStatus;
import com.staynest.api.enums.PropertyStatus;
import com.staynest.api.repository.BookingRepository;
import com.staynest.api.repository.PropertyRepository;
import com.staynest.api.service.impl.HostDashboardServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * HostDashboardServiceImpl had no tests (JaCoCo: 19/19 lines missed).
 * Beyond the mapping, this pins the query windows: earnings are summed
 * over the current calendar month (UTC) for CONFIRMED+COMPLETED bookings,
 * and upcoming check-ins look exactly 7 days ahead for CONFIRMED only.
 */
@ExtendWith(MockitoExtension.class)
class HostDashboardServiceImplTest {

    @Mock private PropertyRepository propertyRepository;
    @Mock private BookingRepository bookingRepository;

    @InjectMocks
    private HostDashboardServiceImpl service;

    @Test
    void dashboardAggregatesCountsAndFormatsEarnings() {
        UUID hostId = UUID.randomUUID();
        when(propertyRepository.countByHostIdAndStatus(hostId, PropertyStatus.ACTIVE)).thenReturn(3L);
        when(bookingRepository.countByHostIdAndStatus(hostId, BookingStatus.PENDING)).thenReturn(2L);
        when(bookingRepository.countUpcomingCheckInsForHost(eq(hostId), any(LocalDate.class), any(LocalDate.class), eq(List.of(BookingStatus.CONFIRMED))))
                .thenReturn(4L);
        when(bookingRepository.sumHostEarningsForMonth(eq(hostId), eq(List.of(BookingStatus.CONFIRMED, BookingStatus.COMPLETED)), any(Instant.class), any(Instant.class)))
                .thenReturn(123456L);

        HostDashboardResponse response = service.getDashboard(hostId);

        assertThat(response.getActiveListings()).isEqualTo(3);
        assertThat(response.getPendingBookingRequests()).isEqualTo(2);
        assertThat(response.getUpcomingCheckIns()).isEqualTo(4);
        assertThat(response.getEarningsThisMonthPaise()).isEqualTo(123456L);
        assertThat(response.getEarningsThisMonthInr()).isEqualTo("1234.56");
    }

    @Test
    void dashboardQueriesUseCurrentMonthAndSevenDayWindow() {
        UUID hostId = UUID.randomUUID();
        when(propertyRepository.countByHostIdAndStatus(any(), any())).thenReturn(0L);
        when(bookingRepository.countByHostIdAndStatus(any(), any())).thenReturn(0L);
        when(bookingRepository.countUpcomingCheckInsForHost(any(), any(), any(), any())).thenReturn(0L);
        when(bookingRepository.sumHostEarningsForMonth(any(), any(), any(), any())).thenReturn(0L);

        service.getDashboard(hostId);

        ArgumentCaptor<LocalDate> from = ArgumentCaptor.forClass(LocalDate.class);
        ArgumentCaptor<LocalDate> to = ArgumentCaptor.forClass(LocalDate.class);
        verify(bookingRepository).countUpcomingCheckInsForHost(eq(hostId), from.capture(), to.capture(), any());
        assertThat(to.getValue()).isEqualTo(from.getValue().plusDays(7));
        assertThat(from.getValue()).isEqualTo(LocalDate.now());

        ArgumentCaptor<Instant> monthStart = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> monthEnd = ArgumentCaptor.forClass(Instant.class);
        verify(bookingRepository).sumHostEarningsForMonth(eq(hostId), any(), monthStart.capture(), monthEnd.capture());
        assertThat(monthStart.getValue().atZone(java.time.ZoneOffset.UTC).getDayOfMonth()).isEqualTo(1);
        assertThat(monthEnd.getValue()).isAfter(monthStart.getValue());
    }

    @Test
    void zeroEarningsFormatsAsZeroRupees() {
        UUID hostId = UUID.randomUUID();
        when(propertyRepository.countByHostIdAndStatus(any(), any())).thenReturn(0L);
        when(bookingRepository.countByHostIdAndStatus(any(), any())).thenReturn(0L);
        when(bookingRepository.countUpcomingCheckInsForHost(any(), any(), any(), any())).thenReturn(0L);
        when(bookingRepository.sumHostEarningsForMonth(any(), any(), any(), any())).thenReturn(0L);

        assertThat(service.getDashboard(hostId).getEarningsThisMonthInr()).isEqualTo("0.00");
    }
}
