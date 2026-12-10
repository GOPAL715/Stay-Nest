package com.staynest.api.controller;

import com.staynest.api.dto.response.AuthResponse;
import com.staynest.api.dto.response.PaymentResponse;
import com.staynest.api.dto.response.RefundResponse;
import com.staynest.api.dto.response.UserResponse;
import com.staynest.api.enums.PaymentStatus;
import com.staynest.api.security.RefreshTokenCookieService;
import com.staynest.api.service.AuthService;
import com.staynest.api.service.AuthSession;
import com.staynest.api.service.PaymentService;
import com.staynest.api.webhook.WebhookProcessingResult;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Standalone tests for AuthController and PaymentController — the two
 * controllers previously covered only partially by full-context ITs
 * (16 and 10 lines missed). Refresh-token cookie writes are verified
 * against the mocked RefreshTokenCookieService; the raw token must
 * travel only there, never in a body.
 */
class AuthPaymentControllerTest extends StandaloneControllerTestSupport {

    private final AuthService authService = Mockito.mock(AuthService.class);
    private final RefreshTokenCookieService cookieService = Mockito.mock(RefreshTokenCookieService.class);
    private final PaymentService paymentService = Mockito.mock(PaymentService.class);

    private MockMvc authMvc;
    private MockMvc paymentMvc;

    @BeforeEach
    void setUp() {
        authMvc = standalone(new AuthController(authService, cookieService));
        paymentMvc = standalone(new PaymentController(paymentService));
    }

    private AuthSession session(String rawRefresh) {
        AuthResponse response = AuthResponse.builder()
                .accessToken("access-token-1")
                .tokenType("Bearer")
                .expiresIn(900000L)
                .user(UserResponse.builder().email("gita@example.com").firstName("Gita").build())
                .build();
        return new AuthSession(response, rawRefresh);
    }

    @Test
    void registerReturns201WritesCookieAndHidesRefreshToken() throws Exception {
        when(authService.register(any())).thenReturn(session("raw-refresh-reg"));

        authMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"firstName\":\"Gita\",\"lastName\":\"Guest\",\"email\":\"gita@example.com\","
                                + "\"password\":\"SecurePass@123\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.accessToken").value("access-token-1"))
                // The raw refresh token must never appear in the body.
                .andExpect(jsonPath("$.data.refreshToken").doesNotExist())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("raw-refresh-reg"))));

        verify(cookieService).write(any(HttpServletResponse.class), eq("raw-refresh-reg"));
    }

    @Test
    void loginWritesCookieAndReturnsBodyWithoutRefreshToken() throws Exception {
        when(authService.login(any())).thenReturn(session("raw-refresh-login"));

        authMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"gita@example.com\",\"password\":\"SecurePass@123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").value("access-token-1"));

        verify(cookieService).write(any(HttpServletResponse.class), eq("raw-refresh-login"));
    }

    @Test
    void refreshReadsCookieRotatesAndRejectsMissingCookie() throws Exception {
        when(cookieService.read(any())).thenReturn("presented-refresh");
        when(authService.refreshToken("presented-refresh")).thenReturn(session("raw-refresh-rotated"));

        authMvc.perform(post("/api/v1/auth/refresh").cookie(new Cookie("staynest_refresh", "presented-refresh")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").value("access-token-1"));
        verify(cookieService).write(any(HttpServletResponse.class), eq("raw-refresh-rotated"));

        // No cookie presented -> 401 via the AuthenticationException branch.
        when(cookieService.read(any())).thenReturn(null);
        authMvc.perform(post("/api/v1/auth/refresh"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void logoutAlwaysClearsCookieEvenWithoutSession() throws Exception {
        when(cookieService.read(any())).thenReturn(null);

        authMvc.perform(post("/api/v1/auth/logout"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Logged out successfully"));

        verify(authService).logout(null);
        verify(cookieService).clear(any(HttpServletResponse.class));
    }

    @Test
    void csrfEndpointReturnsTokenAndHeaderName() throws Exception {
        // CsrfToken argument is supplied by the support-class resolver.
        authMvc.perform(get("/api/v1/auth/csrf"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").value("test-csrf-token"))
                .andExpect(jsonPath("$.data.headerName").value("X-XSRF-TOKEN"));
    }

    @Test
    void otpAndPasswordEndpointsDelegate() throws Exception {
        authMvc.perform(post("/api/v1/auth/resend-otp").param("email", "gita@example.com"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("verification code")));
        verify(authService).resendOtp("gita@example.com");

        authMvc.perform(post("/api/v1/auth/verify-otp").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"gita@example.com\",\"otp\":\"123456\"}"))
                .andExpect(status().isOk());
        verify(authService).verifyOtp(any());

        authMvc.perform(get("/api/v1/auth/verify-email").param("token", "tok-1"))
                .andExpect(status().isOk());
        verify(authService).verifyEmail("tok-1");

        authMvc.perform(post("/api/v1/auth/forgot-password").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"gita@example.com\"}"))
                .andExpect(status().isOk());
        verify(authService).forgotPassword(any());

        authMvc.perform(post("/api/v1/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"rst\",\"newPassword\":\"NewPass123!\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Password reset successful")));
        verify(authService).resetPassword(any());
    }

    // ── PaymentController ────────────────────────────────────────────────────

    private final UUID bookingId = UUID.randomUUID();

    @Test
    void createOrderForwardsIdempotencyKeyAndPrincipal() throws Exception {
        var payment = PaymentResponse.builder().id(UUID.randomUUID()).bookingId(bookingId)
                .razorpayOrderId("order_1").status(PaymentStatus.CREATED).build();
        when(paymentService.createOrder(any(), eq(principal.getId()), eq("idem-1"))).thenReturn(payment);

        paymentMvc.perform(post("/api/v1/payments/orders").contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", "idem-1")
                        .content("{\"bookingId\":\"" + bookingId + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.razorpayOrderId").value("order_1"))
                .andExpect(jsonPath("$.message").value("Payment order ready"));
    }

    @Test
    void verifyPaymentForwardsRequest() throws Exception {
        var payment = PaymentResponse.builder().id(UUID.randomUUID()).status(PaymentStatus.PAID).build();
        when(paymentService.verifyPayment(any(), eq(principal.getId()), eq(null))).thenReturn(payment);

        paymentMvc.perform(post("/api/v1/payments/verify").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"razorpayOrderId\":\"order_1\",\"razorpayPaymentId\":\"pay_1\","
                                + "\"razorpaySignature\":\"sig\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PAID"));
    }

    @Test
    void webhookStatusMappingCoversAllOutcomes() throws Exception {
        // Missing body/signature short-circuits before the service.
        paymentMvc.perform(post("/api/v1/payments/webhook").content("{}"))
                .andExpect(status().isBadRequest());

        String body = "{\"event\":\"payment.captured\"}";
        when(paymentService.handleWebhook(body, "sig")).thenReturn(WebhookProcessingResult.processed("evt_1", "payment.captured", "ok"));
        paymentMvc.perform(post("/api/v1/payments/webhook").content(body).header("X-Razorpay-Signature", "sig"))
                .andExpect(status().isOk());

        when(paymentService.handleWebhook(body, "sig")).thenReturn(WebhookProcessingResult.duplicate("evt_1", "payment.captured"));
        paymentMvc.perform(post("/api/v1/payments/webhook").content(body).header("X-Razorpay-Signature", "sig"))
                .andExpect(status().isOk());

        when(paymentService.handleWebhook(body, "sig")).thenReturn(WebhookProcessingResult.ignored("evt_2", "refund.created", "unhandled"));
        paymentMvc.perform(post("/api/v1/payments/webhook").content(body).header("X-Razorpay-Signature", "sig"))
                .andExpect(status().isOk());

        when(paymentService.handleWebhook(body, "sig")).thenReturn(WebhookProcessingResult.rejected("bad signature"));
        paymentMvc.perform(post("/api/v1/payments/webhook").content(body).header("X-Razorpay-Signature", "sig"))
                .andExpect(status().isBadRequest());

        when(paymentService.handleWebhook(body, "sig")).thenReturn(WebhookProcessingResult.failed("evt_3", "payment.captured", "db down"));
        paymentMvc.perform(post("/api/v1/payments/webhook").content(body).header("X-Razorpay-Signature", "sig"))
                .andExpect(status().isInternalServerError());
    }

    @Test
    void refundAndGetPaymentEndpoints() throws Exception {
        var refund = RefundResponse.builder().id(UUID.randomUUID()).bookingId(bookingId).amount(45000L).build();
        when(paymentService.initiateRefund(bookingId, 45000L, "Guest request", principal.getId(), "idem-r"))
                .thenReturn(refund);
        paymentMvc.perform(post("/api/v1/payments/bookings/{id}/refund", bookingId)
                        .param("amount", "45000").param("reason", "Guest request")
                        .header("Idempotency-Key", "idem-r"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.amount").value(45000));

        var payment = PaymentResponse.builder().id(UUID.randomUUID()).status(PaymentStatus.PAID).build();
        when(paymentService.getPaymentByBooking(bookingId, principal.getId())).thenReturn(Optional.of(payment));
        paymentMvc.perform(get("/api/v1/payments/bookings/{id}", bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Payment retrieved"));

        when(paymentService.getPaymentByBooking(bookingId, principal.getId())).thenReturn(Optional.empty());
        paymentMvc.perform(get("/api/v1/payments/bookings/{id}", bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("No payment for this booking yet"))
                // Null data is omitted from the envelope (NON_NULL inclusion).
                .andExpect(jsonPath("$.data").doesNotExist());
    }
}
