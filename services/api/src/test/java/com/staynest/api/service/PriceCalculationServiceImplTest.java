package com.staynest.api.service;

import com.staynest.api.entity.Property;
import com.staynest.api.exception.BusinessRuleException;
import com.staynest.api.service.impl.PriceCalculationServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * PriceCalculationServiceImpl arithmetic against the platform-config
 * percentages, including the check-out-not-after-check-in guard that
 * the booking flows' mocks otherwise bypass.
 */
class PriceCalculationServiceImplTest {

    private final PlatformConfigService configService = Mockito.mock(PlatformConfigService.class);
    private PriceCalculationServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new PriceCalculationServiceImpl(configService);
        Mockito.lenient().when(configService.getIntValue(Mockito.anyString(), Mockito.anyInt()))
                .thenAnswer(inv -> inv.getArgument(1));
    }

    private Property property() {
        return Property.builder().basePricePerNight(500000L).cleaningFee(100000L).build();
    }

    @Test
    void calculatesSubtotalFeesTaxesAndTotal() {
        var result = service.calculate(property(), LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 5));

        assertThat(result.getNumNights()).isEqualTo(4);
        assertThat(result.getNightlyRate()).isEqualTo(500000L);
        assertThat(result.getSubtotal()).isEqualTo(2000000L);
        assertThat(result.getPlatformFee()).isEqualTo(200000L);   // 10% of subtotal
        assertThat(result.getTaxes()).isEqualTo(414000L);         // 18% of (subtotal+cleaning+fee)
        assertThat(result.getTotalAmount()).isEqualTo(2714000L);
        assertThat(result.getPlatformFeePercent()).isEqualTo(10);
        assertThat(result.getTaxRatePercent()).isEqualTo(18);
    }

    @Test
    void configuredPercentsOverrideDefaults() {
        Mockito.when(configService.getIntValue("service_fee_percent", 10)).thenReturn(12);
        Mockito.when(configService.getIntValue("tax_rate_default", 18)).thenReturn(5);

        var result = service.calculate(property(), LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 2));

        assertThat(result.getPlatformFeePercent()).isEqualTo(12);
        assertThat(result.getTaxRatePercent()).isEqualTo(5);
        // subtotal 500000, fee 60000, taxable 660000, tax 33000, total 693000
        assertThat(result.getTotalAmount()).isEqualTo(693000L);
    }

    @Test
    void checkOutNotAfterCheckInRejected() {
        assertThrows(BusinessRuleException.class, () -> service.calculate(
                property(), LocalDate.of(2027, 1, 5), LocalDate.of(2027, 1, 5)));
        assertThrows(BusinessRuleException.class, () -> service.calculate(
                property(), LocalDate.of(2027, 1, 5), LocalDate.of(2027, 1, 4)));
    }
}
