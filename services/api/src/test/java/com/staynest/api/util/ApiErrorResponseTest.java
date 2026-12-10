package com.staynest.api.util;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ApiErrorResponse factories: the generic of() factory (otherwise
 * untested) and the validation factory used by GlobalExceptionHandler.
 * Null fields are excluded from JSON (NON_NULL) — asserted via the
 * envelope's getters here, serialization itself is covered by ITs.
 */
class ApiErrorResponseTest {

    @Test
    void ofBuildsFailureEnvelopeWithoutErrors() {
        ApiErrorResponse response = ApiErrorResponse.of("Something broke", "/api/v1/things");

        assertThat(response.isSuccess()).isFalse();
        assertThat(response.getMessage()).isEqualTo("Something broke");
        assertThat(response.getPath()).isEqualTo("/api/v1/things");
        assertThat(response.getTimestamp()).isNotNull();
        assertThat(response.getErrors()).isNull();
    }

    @Test
    void validationErrorCarriesFieldErrors() {
        var errors = List.of(
                ApiErrorResponse.FieldValidationError.builder().field("email").message("must not be blank").build(),
                ApiErrorResponse.FieldValidationError.builder().field("otp").message("must be exactly 6 digits").build());

        ApiErrorResponse response = ApiErrorResponse.validationError("/api/v1/auth/verify-otp", errors);

        assertThat(response.isSuccess()).isFalse();
        assertThat(response.getMessage()).isEqualTo("Validation failed");
        assertThat(response.getErrors()).containsExactlyElementsOf(errors);
        assertThat(response.getErrors().get(0).getField()).isEqualTo("email");
        assertThat(response.getErrors().get(1).getMessage()).isEqualTo("must be exactly 6 digits");
    }
}
