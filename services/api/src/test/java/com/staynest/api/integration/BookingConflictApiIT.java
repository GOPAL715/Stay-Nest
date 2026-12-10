package com.staynest.api.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.staynest.api.dto.request.CreateBookingRequest;
import com.staynest.api.entity.Property;
import com.staynest.api.entity.User;
import com.staynest.api.enums.BookingMode;
import com.staynest.api.enums.CancellationPolicy;
import com.staynest.api.enums.PropertyStatus;
import com.staynest.api.enums.PropertyType;
import com.staynest.api.enums.UserRole;
import com.staynest.api.enums.UserStatus;
import com.staynest.api.exception.BookingDateConflictException;
import com.staynest.api.repository.BookingRepository;
import com.staynest.api.repository.PropertyRepository;
import com.staynest.api.repository.UserRepository;
import com.staynest.api.service.BookingService;
import com.staynest.api.util.ApiResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * Focused API-level test for the booking conflict contract.
 *
 * <p>Verifies the end-to-end HTTP behaviour introduced in Phase 2:
 * a successful booking returns 201, an overlapping booking returns
 * 409 with a friendly message, and no PostgreSQL internals are ever
 * leaked to the client. Deliberately narrow - it is not a full web suite.
 */
@AutoConfigureMockMvc
class BookingConflictApiIT extends AbstractPostgresIntegrationTest {

    private static final LocalDate CHECK_IN = LocalDate.of(2030, 10, 10);
    private static final LocalDate CHECK_OUT = LocalDate.of(2030, 10, 15);

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registerPostgres(registry, "booking_conflict_api");
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private BookingService bookingService;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private PropertyRepository propertyRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TransactionTemplate transactionTemplate;

    private UUID propertyId;
    private UUID guestId;

    @BeforeEach
    void setUp() {
        transactionTemplate.executeWithoutResult(s -> {
            bookingRepository.deleteAll();
            propertyRepository.deleteAll();
        });

        User host = transactionTemplate.execute(s -> userRepository.save(User.builder()
                .email("api-host-" + UUID.randomUUID() + "@staynest.test")
                .passwordHash("{noop}not-used-here")
                .firstName("Api").lastName("Host")
                .role(UserRole.HOST).status(UserStatus.ACTIVE)
                .emailVerified(true).build()));

        User guest = transactionTemplate.execute(s -> userRepository.save(User.builder()
                .email("api-guest-" + UUID.randomUUID() + "@staynest.test")
                .passwordHash("{noop}not-used-here")
                .firstName("Api").lastName("Guest")
                .role(UserRole.GUEST).status(UserStatus.ACTIVE)
                .emailVerified(true).build()));

        Property property = transactionTemplate.execute(s -> propertyRepository.save(Property.builder()
                .host(host)
                .title("API Conflict Villa")
                .description("Property used to verify the booking conflict API contract.")
                .propertyType(PropertyType.VILLA)
                .addressLine1("11 Test Road")
                .city("Goa").state("Goa").country("India")
                .maxGuests(4).bedrooms(2)
                .bathrooms(new BigDecimal("2.0"))
                .beds(2)
                .basePricePerNight(100000L)
                .cleaningFee(0L)
                .serviceFeePercent(new BigDecimal("10.00"))
                .bookingMode(BookingMode.INSTANT_BOOK)
                .cancellationPolicy(CancellationPolicy.MODERATE)
                .status(PropertyStatus.ACTIVE)
                .build()));

        this.propertyId = property.getId();
        this.guestId = guest.getId();
    }
    @Test
    @DisplayName("First booking succeeds with 201, overlapping booking returns 409")
    void overlappingBooking_returns409_withFriendlyMessage() throws Exception {
        // First booking succeeds.
        mockMvc.perform(post("/api/v1/bookings")
                        .with(asGuest())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request(CHECK_IN, CHECK_OUT))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.id").exists());

        // Overlapping booking conflicts.
        mockMvc.perform(post("/api/v1/bookings")
                        .with(asGuest())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request(CHECK_IN, CHECK_OUT))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message")
                        .value(BookingDateConflictException.DEFAULT_MESSAGE));
    }

    @Test
    @DisplayName("A non-overlapping booking still succeeds")
    void adjacentBooking_stillSucceeds() throws Exception {
        mockMvc.perform(post("/api/v1/bookings")
                        .with(asGuest())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request(CHECK_IN, CHECK_OUT))))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/bookings")
                        .with(asGuest())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                request(CHECK_OUT, LocalDate.of(2030, 10, 20)))))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("The conflict response never leaks PostgreSQL internals")
    void conflictResponse_doesNotLeakDatabaseDetails() throws Exception {
        bookingService.createBooking(request(CHECK_IN, CHECK_OUT), guestId);

        String body = mockMvc.perform(post("/api/v1/bookings")
                        .with(asGuest())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request(CHECK_IN, CHECK_OUT))))
                .andExpect(status().isConflict())
                .andReturn().getResponse().getContentAsString();

        // No SQL state, no constraint name, no SQL text, no stack frames.
        assertThat(body)
                .doesNotContain("23P01")
                .doesNotContain("exclusion")
                .doesNotContain("ex_bookings")
                .doesNotContain("daterange")
                .doesNotContain("INSERT")
                .doesNotContain("org.postgresql")
                .doesNotContain("at com.staynest");
    }

    @Test
    @DisplayName("An invalid date range is rejected and never stored")
    void invalidDateRange_isRejected() throws Exception {
        // checkOut == checkIn. The existing validation rejects this with a
        // BusinessRuleException, which this project maps to 409 (pre-existing
        // behaviour, unchanged by Phase 2). What matters is that it is NOT
        // treated as a database overlap and nothing is persisted.
        mockMvc.perform(post("/api/v1/bookings")
                        .with(asGuest())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request(CHECK_IN, CHECK_IN))))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message")
                        .value("Check-out date must be after check-in date"));

        assertThat(bookingRepository
                .findByPropertyIdOrderByCreatedAtDesc(propertyId, PageRequest.of(0, 10))
                .getTotalElements())
                .as("no booking row may be created for an invalid range")
                .isZero();
    }

    // -- helpers ---------------------------------------------------------------

    /**
     * Authenticates as the guest created in setUp().
     *
     * <p>@AuthenticationPrincipal User in BookingController expects the JPA
     * entity itself as the principal (that is what JwtAuthenticationFilter puts
     * into the SecurityContext), so the real role is granted here rather than
     * faking it.
     */
    private org.springframework.test.web.servlet.request.RequestPostProcessor asGuest() {
        return authentication(new UsernamePasswordAuthenticationToken(
                userRepository.findById(guestId).orElseThrow(),
                null,
                List.of(new SimpleGrantedAuthority("ROLE_GUEST"))));
    }

    private CreateBookingRequest request(LocalDate checkIn, LocalDate checkOut) {        return CreateBookingRequest.builder()
                .propertyId(propertyId)
                .checkInDate(checkIn)
                .checkOutDate(checkOut)
                .numGuests(2)
                .build();
    }
}
