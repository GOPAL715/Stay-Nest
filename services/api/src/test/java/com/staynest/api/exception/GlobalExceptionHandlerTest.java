package com.staynest.api.exception;

import com.staynest.api.util.ApiErrorResponse;
import com.staynest.api.util.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * Direct unit tests for the GlobalExceptionHandler mappings. The ITs
 * exercise a few of these end-to-end (404/401 paths); this pins every
 * branch — statuses, the generic 403 message (which must not leak the
 * internal reason), validation field errors, and the catch-all 500.
 */
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();
    private HttpServletRequest request;

    @BeforeEach
    void setUp() {
        request = Mockito.mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/v1/properties");
        when(request.getMethod()).thenReturn("POST");
    }

    @Test
    void resourceNotFoundMapsTo404WithMessage() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleResourceNotFound(new ResourceNotFoundException("Property not found"), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody().getMessage()).isEqualTo("Property not found");
        assertThat(response.getBody().getPath()).isEqualTo("/api/v1/properties");
        assertThat(response.getBody().isSuccess()).isFalse();
    }

    @Test
    void businessRuleUsesExceptionStatus() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleBusinessRule(new BusinessRuleException("Dates overlap"), request);

        // BusinessRuleException carries HttpStatus.CONFLICT (see its ctor).
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody().getMessage()).isEqualTo("Dates overlap");
    }

    @Test
    void conflictUsesExceptionStatus() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleBusinessRule(new ConflictException("Already exists"), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void bookingDateConflictUsesExceptionStatus() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleBusinessRule(new BookingDateConflictException("Overlap"), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void authenticationMapsTo401() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleAuthentication(new AuthenticationException("Token expired"), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody().getMessage()).isEqualTo("Token expired");
    }

    @Test
    void accessDeniedHidesInternalReason() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleAccessDenied(new AccessDeniedException("Host id 42 does not own property 7"), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody().getMessage())
                .isEqualTo("You do not have permission to perform this action");
    }

    @Test
    void authorizationExceptionAlsoMapsTo403Generic() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleAccessDenied(new AuthorizationException("admin only"), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void validationErrorsMapFieldsTo400() throws Exception {
        BeanPropertyBindingResult bindingResult = new BeanPropertyBindingResult(new Object(), "request");
        bindingResult.addError(new FieldError("request", "email", "must not be blank"));
        bindingResult.addError(new FieldError("request", "overallRating", "must be <= 5"));
        MethodParameter parameter = Mockito.mock(MethodParameter.class);
        MethodArgumentNotValidException ex = new MethodArgumentNotValidException(parameter, bindingResult);

        ResponseEntity<ApiErrorResponse> response = handler.handleValidation(ex, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().getErrors())
                .extracting(ApiErrorResponse.FieldValidationError::getField)
                .containsExactly("email", "overallRating");
        assertThat(response.getBody().getErrors())
                .extracting(ApiErrorResponse.FieldValidationError::getMessage)
                .containsExactly("must not be blank", "must be <= 5");
    }

    @Test
    void applicationExceptionUsesItsStatus() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleApplication(new BusinessRuleException("nope"), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody().getMessage()).isEqualTo("nope");
    }

    @Test
    void noResourceFoundMapsTo404WithPath() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleNoResourceFound(new NoResourceFoundException(org.springframework.http.HttpMethod.GET, "/missing/thing", "/missing/thing"), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody().getMessage()).contains("/missing/thing");
    }

    @Test
    void unknownExceptionWithCauseStillMapsToGeneric500() {
        var ex = new IllegalStateException("wrapped failure", new IllegalArgumentException("root cause detail"));

        ResponseEntity<ApiResponse<Void>> response = handler.handleGeneral(ex, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody().getMessage())
                .isEqualTo("An unexpected error occurred. Please try again later.");
        assertThat(response.getBody().getMessage()).doesNotContain("root cause detail");
    }

    @Test
    void unknownExceptionMapsTo500WithoutLeakingDetails() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleGeneral(new IllegalStateException("db password=hunter2"), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody().getMessage())
                .isEqualTo("An unexpected error occurred. Please try again later.");
        assertThat(response.getBody().getMessage()).doesNotContain("hunter2");
    }
}
