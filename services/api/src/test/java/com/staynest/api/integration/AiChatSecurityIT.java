package com.staynest.api.integration;

import com.staynest.api.entity.Property;
import com.staynest.api.entity.User;
import com.staynest.api.enums.BookingMode;
import com.staynest.api.enums.CancellationPolicy;
import com.staynest.api.enums.PropertyStatus;
import com.staynest.api.enums.PropertyType;
import com.staynest.api.enums.UserRole;
import com.staynest.api.enums.UserStatus;
import com.staynest.api.repository.PropertyRepository;
import com.staynest.api.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AI concierge end-to-end against a REAL PostgreSQL database: the demo
 * provider answers without any API key, grounded in a listing seeded
 * through the repositories. Also pins the security contract — the
 * endpoint is authenticated like every other non-public API route.
 */
@AutoConfigureMockMvc
class AiChatSecurityIT extends AbstractPostgresIntegrationTest {

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registerPostgres(registry, "ai_chat");
    }

    private static final String PASSWORD = "Str0ngPassword!";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private PropertyRepository propertyRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private TransactionTemplate transactionTemplate;

    private String guestEmail;
    private String guestToken;

    @BeforeEach
    void setUp() throws Exception {
        transactionTemplate.executeWithoutResult(s -> propertyRepository.deleteAll());

        guestEmail = "chat-user-" + UUID.randomUUID() + "@staynest.test";
        UUID hostId = transactionTemplate.execute(s -> userRepository.save(User.builder()
                .email("chat-host-" + UUID.randomUUID() + "@staynest.test")
                .passwordHash(passwordEncoder.encode(PASSWORD))
                .firstName("Chat").lastName("Host")
                .role(UserRole.HOST).status(UserStatus.ACTIVE)
                .emailVerified(true).failedLoginAttempts(0).build())).getId();
        transactionTemplate.executeWithoutResult(s -> userRepository.save(User.builder()
                .email(guestEmail)
                .passwordHash(passwordEncoder.encode(PASSWORD))
                .firstName("Chat").lastName("Guest")
                .role(UserRole.GUEST).status(UserStatus.ACTIVE)
                .emailVerified(true).failedLoginAttempts(0).build()));
        transactionTemplate.executeWithoutResult(s -> propertyRepository.save(Property.builder()
                .host(userRepository.findById(hostId).orElseThrow())
                .title("Sunny Beach Villa")
                .description("Seeded for AI concierge tests.")
                .propertyType(PropertyType.VILLA)
                .addressLine1("1 Palm Road").city("Goa").state("Goa").country("India")
                .maxGuests(6).bedrooms(3)
                .bathrooms(new BigDecimal("2.0")).beds(3)
                .basePricePerNight(250_000L).cleaningFee(0L)
                .serviceFeePercent(new BigDecimal("10.00"))
                .bookingMode(BookingMode.INSTANT_BOOK)
                .cancellationPolicy(CancellationPolicy.FLEXIBLE)
                .status(PropertyStatus.ACTIVE)
                .build()));

        guestToken = loginAndCaptureAccessToken();
    }

    private String loginAndCaptureAccessToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("email", guestEmail, "password", PASSWORD))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("accessToken").asString();
    }

    private String chatBody(String userMessage) throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "messages", List.of(Map.of("role", "user", "content", userMessage))));
    }

    @Test
    @DisplayName("unauthenticated chat requests are rejected")
    void unauthenticatedRequestIsRejected() throws Exception {
        mockMvc.perform(post("/api/v1/ai/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(chatBody("villa in Goa")))
                // No bearer entry point is configured, so unauthenticated
                // requests are rejected with 403 (as elsewhere in this API).
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("search question returns a reply grounded in the matching listing")
    void searchQuestionReturnsGroundedReplyAndSuggestion() throws Exception {
        mockMvc.perform(post("/api/v1/ai/chat")
                        .header("Authorization", "Bearer " + guestToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(chatBody("villa in Goa under \u20B95,000 for 4 guests")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.demoMode").value(true))
                .andExpect(jsonPath("$.data.provider").value("demo"))
                .andExpect(jsonPath("$.data.reply").value(
                        org.hamcrest.Matchers.containsString("Sunny Beach Villa")))
                .andExpect(jsonPath("$.data.suggestions[0].title").value("Sunny Beach Villa"))
                .andExpect(jsonPath("$.data.suggestions[0].city").value("Goa"))
                .andExpect(jsonPath("$.data.suggestions[0].basePricePerNight").value(250000));
    }

    @Test
    @DisplayName("payment question is answered without suggestions")
    void paymentQuestionIsAnswered() throws Exception {
        mockMvc.perform(post("/api/v1/ai/chat")
                        .header("Authorization", "Bearer " + guestToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(chatBody("How do payments and refunds work?")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reply").value(
                        org.hamcrest.Matchers.containsString("Razorpay")))
                .andExpect(jsonPath("$.data.suggestions").isEmpty());
    }

    @Test
    @DisplayName("empty conversation is a validation error, not a 500")
    void emptyConversationIsRejected() throws Exception {
        mockMvc.perform(post("/api/v1/ai/chat")
                        .header("Authorization", "Bearer " + guestToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"messages\":[]}"))
                .andExpect(status().isBadRequest());
    }
}
