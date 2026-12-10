package com.staynest.api.ai;

import com.staynest.api.dto.response.AiChatResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.StringJoiner;

/**
 * LLM-backed concierge over any OpenAI-compatible chat-completions API
 * (a local Ollama server by default, or OpenAI/Groq/OpenRouter/...),
 * configured by {@code app.ai.provider=openai-compatible} (or {@code ollama})
 * plus base URL, API key and model — see {@code application.yml} /
 * {@code .env.example}.
 *
 * <p>The model receives the same grounded context as the demo provider:
 * its system prompt lists the real properties the search layer found, and
 * it is instructed not to invent others. The structured suggestions are
 * attached by the service regardless of what the prose says, so the UI
 * cards always link to genuine listings.
 *
 * <p>Every failure (timeout, upstream 5xx) surfaces as
 * {@link AiProviderException}; the service then falls back to
 * {@link DemoAiProvider} instead of failing the request.
 *
 * <p>The API key is optional: local servers such as Ollama
 * ({@code http://localhost:11434/v1}, model e.g. {@code llama3.2:3b})
 * ignore authentication, so no {@code Authorization} header is sent when
 * {@code AI_API_KEY} is blank. Selecting {@code AI_PROVIDER=ollama} in
 * configuration resolves to this provider.
 */
@Component
@Slf4j
public class OpenAiCompatibleAiProvider implements AiChatProvider {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String apiKey;
    private final String model;

    public OpenAiCompatibleAiProvider(
            @Value("${app.ai.openai.base-url:http://localhost:11434/v1}") String baseUrl,
            @Value("${app.ai.openai.api-key:}") String apiKey,
            @Value("${app.ai.openai.model:llama3.2:3b}") String model,
            ObjectMapper objectMapper) {
        this.apiKey = apiKey;
        this.model = model;
        this.objectMapper = objectMapper;

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        requestFactory.setReadTimeout(Duration.ofSeconds(45));
        this.restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .baseUrl(baseUrl)
                .build();
    }

    @Override
    public String name() {
        return "openai-compatible";
    }

    @Override
    public String complete(AiChatContext context) {
        try {
            String requestBody = objectMapper.writeValueAsString(buildRequest(context));
            RestClient.RequestBodySpec request = restClient.post()
                    .uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON);
            // Ollama and other local servers need no key; hosted APIs do.
            if (apiKey != null && !apiKey.isBlank()) {
                request.header("Authorization", "Bearer " + apiKey);
            }
            String responseBody = request
                    .body(requestBody)
                    .retrieve()
                    .body(String.class);
            if (responseBody == null || responseBody.isBlank()) {
                throw new AiProviderException("AI provider returned an empty response");
            }
            String content = objectMapper.readTree(responseBody)
                    .path("choices").path(0).path("message").path("content").asString(null);
            if (content == null || content.isBlank()) {
                throw new AiProviderException("AI provider returned no message content");
            }
            return content.trim();
        } catch (AiProviderException e) {
            throw e;
        } catch (Exception e) {
            throw new AiProviderException("AI provider call failed: " + e.getMessage(), e);
        }
    }

    private ObjectNode buildRequest(AiChatContext context) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", model);
        root.put("temperature", 0.4);

        ArrayNode messages = root.putArray("messages");
        messages.add(objectMapper.createObjectNode()
                .put("role", "system")
                .put("content", systemPrompt(context)));

        // Bound the history sent upstream: cost and latency grow with it,
        // and the demo provider (the fallback) only ever reads the last turn.
        List<AiChatContext.AiConversationMessage> history = context.messages();
        for (AiChatContext.AiConversationMessage message :
                history.subList(Math.max(0, history.size() - 10), history.size())) {
            messages.add(objectMapper.createObjectNode()
                    .put("role", message.role())
                    .put("content", message.content()));
        }
        return root;
    }

    private String systemPrompt(AiChatContext context) {
        StringJoiner catalog = new StringJoiner("\n");
        for (AiChatResponse.PropertySuggestion s : context.suggestions()) {
            catalog.add("- \"" + s.getTitle() + "\" in " + s.getCity() + ", "
                    + s.getPropertyType() + ", \u20B9"
                    + String.format("%,d", s.getBasePricePerNight() / 100)
                    + "/night, sleeps " + s.getMaxGuests());
        }
        String available = catalog.length() == 0
                ? "No properties matched the user's criteria."
                : "Properties matching the user's criteria:\n" + catalog;
        return "You are the StayNest concierge, a friendly travel assistant for a property-rental "
                + "platform.\n" + available + "\n"
                + "Rules: recommend only the properties listed above; never invent listings, "
                + "prices or policies. Prices are per night in Indian rupees. If nothing matches, "
                + "say so and suggest adjusting the city or budget. Payment questions: bookings are "
                + "paid via Razorpay after host confirmation; refunds go to the original payment "
                + "method. Keep answers concise and helpful.";
    }
}
