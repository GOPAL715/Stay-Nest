package com.staynest.api.integration;

import com.staynest.api.entity.Booking;
import com.staynest.api.entity.Property;
import com.staynest.api.entity.User;
import com.staynest.api.enums.BookingMode;
import com.staynest.api.enums.BookingStatus;
import com.staynest.api.enums.CancellationPolicy;
import com.staynest.api.enums.PaymentStatus;
import com.staynest.api.enums.PropertyStatus;
import com.staynest.api.enums.PropertyType;
import com.staynest.api.enums.UserRole;
import com.staynest.api.enums.UserStatus;
import com.staynest.api.payment.DemoPaymentGateway;
import com.staynest.api.repository.BookingRepository;
import com.staynest.api.repository.PaymentRepository;
import com.staynest.api.repository.PropertyRepository;
import com.staynest.api.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Phase 4 — payment ENDPOINT security over real HTTP.
 *
 * <p>Complements {@link PaymentLifecycleIT}: that one exercises the service
 * against the database, this one proves the HTTP surface — who may call what,
 * what the webhook accepts, and that no secret escapes in a response body.
 */
@AutoConfigureMockMvc
class PaymentApiSecurityIT extends AbstractPostgresIntegrationTest {

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registerPostgres(registry, "payment_api_security");
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private DemoPaymentGateway gateway;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private PropertyRepository propertyRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TransactionTemplate transactionTemplate;

    private UUID guestId;
    private UUID hostId;
    private UUID adminId;
    private UUID otherGuestId;
    private UUID propertyId;
    private static final long TOTAL_AMOUNT = 400_000L;

    @BeforeEach
    void setUp() {
        transactionTemplate.executeWithoutResult(s -> {
            paymentRepository.deleteAll();
            bookingRepository.deleteAll();
            propertyRepository.deleteAll();
        });

        guestId = saveUser("guest", UserRole.GUEST);
        otherGuestId = saveUser("other", UserRole.GUEST);
        hostId = saveUser("host", UserRole.HOST);
        adminId = saveUser("admin", UserRole.SUPER_ADMIN);

        this.propertyId = transactionTemplate.execute(s -> propertyRepository.save(
                Property.builder()
                        .host(userRepository.findById(hostId).orElseThrow())
                        .title("API Security Villa")
                        .description("Used to verify payment endpoint security.")
                        .propertyType(PropertyType.VILLA)
                        .addressLine1("3 Test Road").city("Goa").state("Goa").country("India")
                        .maxGuests(4).bedrooms(2)
                        .bathrooms(new BigDecimal("2.0")).beds(2)
                        .basePricePerNight(400_000L).cleaningFee(0L)
                        .serviceFeePercent(new BigDecimal("10.00"))
                        .bookingMode(BookingMode.INSTANT_BOOK)
                        .cancellationPolicy(CancellationPolicy.FLEXIBLE)
                        .status(PropertyStatus.ACTIVE)
                        .build()).getId());
    }

    private UUID saveUser(String label, UserRole role) {
        return transactionTemplate.execute(s -> userRepository.save(User.builder()
                .email(label + "-" + UUID.randomUUID() + "@staynest.test")
                .passwordHash("{noop}irrelevant")
                .firstName("Test").lastName("User")
                .role(role).status(UserStatus.ACTIVE)
                .emailVerified(true).failedLoginAttempts(0).build()).getId());
    }

    private UUID confirmedBookingFor(UUID ownerId) {
        return transactionTemplate.execute(s -> bookingRepository.save(Booking.builder()
                .property(propertyRepository.findById(propertyId).orElseThrow())
                .host(userRepository.findById(hostId).orElseThrow())
                .guest(userRepository.findById(ownerId).orElseThrow())
                .checkInDate(LocalDate.of(2033, 6, 1))
                .checkOutDate(LocalDate.of(2033, 6, 4))
                .numGuests(2).numNights(3)
                .status(BookingStatus.CONFIRMED)
                .totalAmount(TOTAL_AMOUNT)
                .cancellationPolicy(CancellationPolicy.FLEXIBLE)
                .build()).getId());
    }

    // ===================================================================
    // Authentication and authorization
    // ===================================================================

    @Test
    @DisplayName("order creation requires authentication")
    void orderCreationRequiresAuthentication() throws Exception {
        UUID bookingId = confirmedBookingFor(guestId);

        mockMvc.perform(post("/api/v1/payments/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId + "\"}"))
                .andExpect(status().is4xxClientError());
    }

    @Test
    @DisplayName("a guest cannot create an order for someone else's booking over HTTP")
    void cannotCreateOrderForAnotherUsersBookingOverHttp() throws Exception {
        UUID theirs = confirmedBookingFor(otherGuestId);

        mockMvc.perform(post("/api/v1/payments/orders")
                        .with(authentication(auth(guestId, UserRole.GUEST)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + theirs + "\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("reading another user's payment is forbidden over HTTP (IDOR)")
    void cannotReadAnotherUsersPaymentOverHttp() throws Exception {
        UUID theirs = confirmedBookingFor(otherGuestId);
        // Give the victim a payment so the read is not merely "not found yet".
        createOrder(theirs, otherGuestId);

        mockMvc.perform(get("/api/v1/payments/bookings/" + theirs)
                        .with(authentication(auth(guestId, UserRole.GUEST))))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("a non-admin cannot issue a refund")
    void nonAdminCannotRefund() throws Exception {
        UUID bookingId = confirmedBookingFor(guestId);

        mockMvc.perform(post("/api/v1/payments/bookings/" + bookingId + "/refund")
                        .with(authentication(auth(guestId, UserRole.GUEST)))
                        .param("reason", "because"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("an admin refund cannot exceed the amount paid")
    void adminRefundIsBoundedByThePaidAmount() throws Exception {
        UUID bookingId = confirmedBookingFor(guestId);
        String orderId = createAndCaptureOrderId(bookingId);
        payViaWebhook(orderId, "pay_api");

        mockMvc.perform(post("/api/v1/payments/bookings/" + bookingId + "/refund")
                        .with(authentication(auth(adminId, UserRole.SUPER_ADMIN)))
                        .param("amount", "9999999")
                        .param("reason", "too much"))
                .andExpect(status().is4xxClientError());
    }

    // ── HTTP helpers ──────────────────────────────────────────────────────────

    private UsernamePasswordAuthenticationToken auth(UUID userId, UserRole role) {
        User user = transactionTemplate.execute(s -> userRepository.findById(userId).orElseThrow());
        return new UsernamePasswordAuthenticationToken(
                user, null, List.of(new SimpleGrantedAuthority("ROLE_" + role.name())));
    }

    /** Marks a payment captured by delivering a correctly-signed provider webhook. */
    private void payViaWebhook(String orderId, String providerPaymentId) throws Exception {
        String body = capturedBody(orderId, providerPaymentId);
        mockMvc.perform(post("/api/v1/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Razorpay-Signature", gateway.hmac(body))
                        .content(body))
                .andExpect(status().isOk());
    }

    private String capturedBody(String orderId, String providerPaymentId) {
        return ("{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"id\":\"%s\",\"order_id\":\"%s\",\"amount\":%d}}}}")
                .formatted(providerPaymentId, orderId, TOTAL_AMOUNT);
    }

    private void createOrder(UUID bookingId, UUID ownerId) throws Exception {
        mockMvc.perform(post("/api/v1/payments/orders")
                        .with(authentication(auth(ownerId, UserRole.GUEST)))
                        .header("Idempotency-Key", "api-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId + "\"}"))
                .andExpect(status().isOk());
    }

    private String createAndCaptureOrderId(UUID bookingId) throws Exception {
        String body = mockMvc.perform(post("/api/v1/payments/orders")
                        .with(authentication(auth(guestId, UserRole.GUEST)))
                        .header("Idempotency-Key", "api-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String marker = "\"razorpayOrderId\":\"";
        int start = body.indexOf(marker) + marker.length();
        return body.substring(start, body.indexOf('"', start));
    }

    private String capturedBody2(String orderId, String providerPaymentId) {
        return capturedBody(orderId, providerPaymentId);
    }

    // ===================================================================
    // Webhook endpoint
    // ===================================================================

    @Test
    @DisplayName("the webhook is public — no session, no CSRF token, just the signature")
    void webhookIsPublicButSignatureAuthenticated() throws Exception {
        UUID bookingId = confirmedBookingFor(guestId);
        String orderId = createAndCaptureOrderId(bookingId);
        String body = capturedBody(orderId, "pay_public");

        // No authentication() post-processor and no CSRF token: this is
        // server-to-server traffic and must not require browser semantics.
        mockMvc.perform(post("/api/v1/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Razorpay-Signature", gateway.hmac(body))
                        .content(body))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("the webhook rejects an invalid signature with 400 (never retryable)")
    void webhookRejectsInvalidSignature() throws Exception {
        String body = capturedBody("order_x", "pay_bad");

        mockMvc.perform(post("/api/v1/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Razorpay-Signature", "wrong-signature")
                        .content(body))
                // 4xx tells the provider not to retry; a blanket 200 would hide
                // a broken signature configuration indefinitely.
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("the webhook rejects a missing signature header")
    void webhookRejectsMissingSignature() throws Exception {
        mockMvc.perform(post("/api/v1/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"event\":\"payment.captured\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("a duplicate webhook delivery is acknowledged, not re-applied")
    void duplicateWebhookOverHttpIsAcknowledged() throws Exception {
        UUID bookingId = confirmedBookingFor(guestId);
        String orderId = createAndCaptureOrderId(bookingId);
        String body = capturedBody(orderId, "pay_dup_http");
        String signature = gateway.hmac(body);

        mockMvc.perform(post("/api/v1/payments/webhook")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signature)
                .content(body)).andExpect(status().isOk());

        // The provider retries after a lost response: acknowledged again.
        mockMvc.perform(post("/api/v1/payments/webhook")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signature)
                .content(body)).andExpect(status().isOk());

        assertThat(paymentRepository.findByBookingId(bookingId).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.PAID);
    }

    // ===================================================================
    // No secret leakage
    // ===================================================================

    @Test
    @DisplayName("no payment response exposes a provider secret")
    void noSecretInPaymentResponses() throws Exception {
        UUID bookingId = confirmedBookingFor(guestId);

        String body = mockMvc.perform(post("/api/v1/payments/orders")
                        .with(authentication(auth(guestId, UserRole.GUEST)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // The Razorpay key/secret/webhook secret must never appear anywhere.
        assertThat(body)
                .doesNotContain("keySecret")
                .doesNotContain("webhookSecret")
                .doesNotContain("RAZORPAY_KEY_SECRET")
                .doesNotContain("RAZORPAY_WEBHOOK_SECRET")
                .doesNotContain("secret\":\"");
        // The amount the SERVER calculated is what the client is told.
        assertThat(body).contains(String.valueOf(TOTAL_AMOUNT));
    }

    @Test
    @DisplayName("a tampered amount in the request body cannot change what is charged")
    void clientSuppliedAmountIsIgnored() throws Exception {
        UUID bookingId = confirmedBookingFor(guestId);

        String body = mockMvc.perform(post("/api/v1/payments/orders")
                        .with(authentication(auth(guestId, UserRole.GUEST)))
                        .contentType(MediaType.APPLICATION_JSON)
                        // An attacker adding a 1-paise amount to try to pay less.
                        .content("{\"bookingId\":\"" + bookingId + "\",\"amount\":1}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // The charged amount is the booking's, not the request's.
        assertThat(body).contains(String.valueOf(TOTAL_AMOUNT));
        assertThat(paymentRepository.findByBookingId(bookingId).orElseThrow().getAmount())
                .isEqualTo(TOTAL_AMOUNT);
    }
}
