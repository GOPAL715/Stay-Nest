package com.staynest.api.exception;

import com.staynest.api.payment.PaymentProviderException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The two constructor shapes of the app's exception types: the formatted
 * (resource, field, value) not-found variant and the message-only
 * provider exception (the (message, cause) variant is exercised by the
 * Razorpay gateway tests).
 */
class ExceptionTypesTest {

    @Test
    void resourceNotFoundFormattedConstructor() {
        UUID id = UUID.randomUUID();

        var ex = new ResourceNotFoundException("Property", "id", id);

        assertThat(ex.getMessage()).isEqualTo("Property not found with id: '" + id + "'");
        assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void resourceNotFoundMessageConstructor() {
        var ex = new ResourceNotFoundException("Booking not found");

        assertThat(ex.getMessage()).isEqualTo("Booking not found");
        assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void paymentProviderExceptionMessageOnly() {
        var ex = new PaymentProviderException("provider unreachable");

        assertThat(ex.getMessage()).isEqualTo("provider unreachable");
        assertThat(ex.getCause()).isNull();
    }

    @Test
    void applicationExceptionTwoArgConstructorDerivesErrorCode() {
        var ex = new ApplicationException("plain failure", org.springframework.http.HttpStatus.BAD_REQUEST);

        assertThat(ex.getMessage()).isEqualTo("plain failure");
        assertThat(ex.getStatus()).isEqualTo(org.springframework.http.HttpStatus.BAD_REQUEST);
        assertThat(ex.getErrorCode()).isEqualTo("BAD_REQUEST");
    }

    @Test
    void rateLimitExceededCarriesRetryAfter() {
        var ex = new RateLimitExceededException("slow down", 42L);

        assertThat(ex.getMessage()).isEqualTo("slow down");
        assertThat(ex.getRetryAfterSeconds()).isEqualTo(42L);
        assertThat(ex.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }
}
