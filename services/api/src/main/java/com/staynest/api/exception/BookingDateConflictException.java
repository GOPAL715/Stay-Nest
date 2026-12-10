package com.staynest.api.exception;

import org.springframework.http.HttpStatus;

/**
 * Raised when a booking (or availability block) cannot be created because the
 * requested dates overlap an existing reservation for the same property.
 *
 * <p>This is the domain-level conflict surfaced to the API client. It can be
 * produced in two ways:
 * <ul>
 *   <li>the application-level pre-check finds an overlap, or</li>
 *   <li>PostgreSQL rejects the insert with SQLSTATE 23P01
 *       ({@code exclusion_violation}) because a concurrent transaction won the
 *       race. The database is the authoritative arbiter in that case.</li>
 * </ul>
 *
 * <p>The client only ever receives the message below — never SQL text,
 * a constraint name, or any other database detail.
 */
public class BookingDateConflictException extends ApplicationException {

    public static final String ERROR_CODE = "BOOKING_DATE_CONFLICT";
    public static final String DEFAULT_MESSAGE =
            "The property is no longer available for the selected dates.";

    public BookingDateConflictException() {
        this(DEFAULT_MESSAGE);
    }

    public BookingDateConflictException(String message) {
        super(message, HttpStatus.CONFLICT, ERROR_CODE);
    }
}
