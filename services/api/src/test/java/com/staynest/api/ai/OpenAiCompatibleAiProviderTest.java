package com.staynest.api.ai;

import com.staynest.api.dto.response.AiChatResponse;
import com.staynest.api.enums.PropertyType;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Wire-format test against a stub OpenAI-compatible server (the same shape
 * Ollama serves on :11434/v1): verifies the request payload, that no
 * Authorization header is sent when no key is configured (Ollama needs
 * none), the reply parsing, and failure mapping to AiProviderException.
 */
class OpenAiCompatibleAiProviderTest {

    private HttpServer server;
    private final AtomicReference<String> capturedBody = new AtomicReference<>();
    private final AtomicReference<String> capturedAuthorization = new AtomicReference<>();
    private final AtomicBoolean failWith500 = new AtomicBoolean(false);
    /** ok | empty | emptychoices — selects the stubbed response shape. */
    private final java.util.concurrent.atomic.AtomicReference<String> responseMode =
            new java.util.concurrent.atomic.AtomicReference<>("ok");

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            capturedAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] payload;
            int status;
            if ("empty".equals(responseMode.get())) {
                status = 200;
                payload = new byte[0];
            } else if ("emptychoices".equals(responseMode.get())) {
                status = 200;
                payload = "{\"choices\":[]}".getBytes(StandardCharsets.UTF_8);
            } else if (failWith500.get()) {
                status = 500;
                payload = "{\"error\":\"boom\"}".getBytes(StandardCharsets.UTF_8);
            } else {
                status = 200;
                payload = ("{\"choices\":[{\"message\":{\"role\":\"assistant\","
                        + "\"content\":\"stubbed reply\"}}]}").getBytes(StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private OpenAiCompatibleAiProvider provider(String apiKey) {
        return new OpenAiCompatibleAiProvider(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                apiKey,
                "llama3.2:3b",
                JsonMapper.builder().build());
    }

    private AiChatContext context() {
        var suggestion = AiChatResponse.PropertySuggestion.builder()
                .id(UUID.randomUUID()).title("Sunny Beach Villa").city("Goa")
                .propertyType("VILLA").basePricePerNight(250_000L).maxGuests(6)
                .build();
        return new AiChatContext(
                List.of(new AiChatContext.AiConversationMessage("user", "villa in Goa for 4 guests")),
                new ChatIntent("Goa", 4, null, PropertyType.VILLA),
                List.of(suggestion),
                List.of());
    }

    @Test
    void sendsChatCompletionWithoutApiKeyAndParsesReply() {
        String reply = provider("").complete(context());

        assertThat(reply).isEqualTo("stubbed reply");
        assertThat(capturedAuthorization.get()).isNull();
        assertThat(capturedBody.get())
                .contains("llama3.2:3b")
                .contains("villa in Goa for 4 guests")
                .contains("Sunny Beach Villa");
    }

    @Test
    void sendsAuthorizationHeaderWhenKeyConfigured() {
        provider("sk-test").complete(context());

        assertThat(capturedAuthorization.get()).isEqualTo("Bearer sk-test");
    }

    @Test
    void upstreamFailureBecomesAiProviderException() {
        failWith500.set(true);

        assertThatThrownBy(() -> provider("").complete(context()))
                .isInstanceOf(AiProviderException.class);
    }

    @Test
    void nameIsOpenAiCompatible() {
        assertThat(provider("").name()).isEqualTo("openai-compatible");
    }

    @Test
    void emptyResponseBodyThrowsAiProviderException() {
        responseMode.set("empty");

        assertThatThrownBy(() -> provider("").complete(context()))
                .isInstanceOf(AiProviderException.class)
                .hasMessageContaining("empty response");
    }

    @Test
    void noMessageContentThrowsAiProviderException() {
        responseMode.set("emptychoices");

        assertThatThrownBy(() -> provider("").complete(context()))
                .isInstanceOf(AiProviderException.class)
                .hasMessageContaining("no message content");
    }

    @Test
    void noSuggestionsPromptStatesNoneMatched() {
        var emptyContext = new AiChatContext(
                List.of(new AiChatContext.AiConversationMessage("user", "villa in Goa")),
                new ChatIntent("Goa", null, null, PropertyType.VILLA),
                List.of(), List.of());

        provider("").complete(emptyContext);

        assertThat(capturedBody.get()).contains("No properties matched");
    }
}
