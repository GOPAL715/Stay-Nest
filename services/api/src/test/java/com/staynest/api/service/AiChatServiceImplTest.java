package com.staynest.api.service;

import com.staynest.api.ai.AiChatProvider;
import com.staynest.api.ai.AiProviderException;
import com.staynest.api.ai.ChatIntentExtractor;
import com.staynest.api.ai.DemoAiProvider;
import com.staynest.api.dto.request.AiChatMessageRequest;
import com.staynest.api.dto.request.AiChatRequest;
import com.staynest.api.dto.request.PropertySearchRequest;
import com.staynest.api.dto.response.AiChatResponse;
import com.staynest.api.dto.response.PropertySummaryResponse;
import com.staynest.api.enums.PropertyStatus;
import com.staynest.api.enums.PropertyType;
import com.staynest.api.exception.BusinessRuleException;
import com.staynest.api.exception.RateLimitExceededException;
import com.staynest.api.repository.PropertyRepository;
import com.staynest.api.service.impl.AiChatServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiChatServiceImplTest {

    @Mock private PropertyService propertyService;
    @Mock private PropertyRepository propertyRepository;
    @Mock private RateLimitService rateLimitService;

    private final DemoAiProvider demoProvider = new DemoAiProvider();
    private AiChatServiceImpl service;
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new AiChatServiceImpl(
                propertyService, propertyRepository, new ChatIntentExtractor(),
                List.of(demoProvider), demoProvider, rateLimitService);
        ReflectionTestUtils.setField(service, "configuredProvider", "demo");
        ReflectionTestUtils.setField(service, "maxRequests", 20);
        ReflectionTestUtils.setField(service, "windowSeconds", 60L);
    }

    private AiChatRequest request(String lastUserMessage) {
        return AiChatRequest.builder()
                .messages(List.of(AiChatMessageRequest.builder()
                        .role("user").content(lastUserMessage).build()))
                .build();
    }

    private PropertySummaryResponse goaVilla() {
        return PropertySummaryResponse.builder()
                .id(UUID.randomUUID())
                .title("Sunny Beach Villa")
                .city("Goa")
                .propertyType(PropertyType.VILLA)
                .basePricePerNight(250_000L)
                .maxGuests(6)
                .coverPhotoUrl("https://example.test/villa.jpg")
                .build();
    }

    @Test
    void demoProviderSearchesWithExtractedCriteriaAndReturnsSuggestions() {
        when(rateLimitService.chatKey(userId.toString())).thenReturn("rl:ai-chat:" + userId);
        when(rateLimitService.tryAcquire("rl:ai-chat:" + userId, 20, 60L)).thenReturn(true);
        when(propertyRepository.findDistinctCitiesByStatus(PropertyStatus.ACTIVE))
                .thenReturn(List.of("Goa"));
        when(propertyService.searchProperties(any(PropertySearchRequest.class), any(Pageable.class)))
                .thenReturn(new PageImpl(List.of(goaVilla())));

        AiChatResponse response = service.chat(
                userId, request("villa in Goa under \u20B95,000 for 4 guests"));

        assertThat(response.isDemoMode()).isTrue();
        assertThat(response.getProvider()).isEqualTo("demo");
        assertThat(response.getReply()).contains("Sunny Beach Villa");
        assertThat(response.getSuggestions()).hasSize(1);
        assertThat(response.getSuggestions().get(0).getBasePricePerNight()).isEqualTo(250_000L);

        ArgumentCaptor<PropertySearchRequest> captor =
                ArgumentCaptor.forClass(PropertySearchRequest.class);
        verify(propertyService).searchProperties(captor.capture(), any(Pageable.class));
        assertThat(captor.getValue().getCity()).isEqualTo("Goa");
        assertThat(captor.getValue().getNumGuests()).isEqualTo(4);
        assertThat(captor.getValue().getMaxPrice()).isEqualTo(500_000L);
        assertThat(captor.getValue().getPropertyType()).isEqualTo(PropertyType.VILLA);
    }

    @Test
    void greetingSkipsSearchEntirely() {
        when(rateLimitService.chatKey(userId.toString())).thenReturn("rl:ai-chat:" + userId);
        when(rateLimitService.tryAcquire("rl:ai-chat:" + userId, 20, 60L)).thenReturn(true);
        when(propertyRepository.findDistinctCitiesByStatus(PropertyStatus.ACTIVE))
                .thenReturn(List.of("Goa"));

        AiChatResponse response = service.chat(userId, request("hello"));

        assertThat(response.getReply()).contains("city");
        assertThat(response.getSuggestions()).isEmpty();
        verify(propertyService, never()).searchProperties(any(), any());
    }

    @Test
    void rejectsWhenLastMessageIsNotFromUser() {
        AiChatRequest bad = AiChatRequest.builder()
                .messages(List.of(AiChatMessageRequest.builder()
                        .role("assistant").content("hi").build()))
                .build();

        assertThatThrownBy(() -> service.chat(userId, bad))
                .isInstanceOf(BusinessRuleException.class);
    }

    @Test
    void rateLimitedUserGets429WithRetryAfter() {
        String key = "rl:ai-chat:" + userId;
        when(rateLimitService.chatKey(userId.toString())).thenReturn(key);
        when(rateLimitService.tryAcquire(key, 20, 60L)).thenReturn(false);
        when(rateLimitService.retryAfterSeconds(key)).thenReturn(42L);

        assertThatThrownBy(() -> service.chat(userId, request("hi")))
                .isInstanceOf(RateLimitExceededException.class)
                .satisfies(e -> assertThat(((RateLimitExceededException) e).getRetryAfterSeconds())
                        .isEqualTo(42L));
    }

    @Test
    void remoteProviderReplyIsUsedWhenConfigured() {
        AiChatProvider remote = mock(AiChatProvider.class);
        when(remote.name()).thenReturn("openai-compatible");
        when(remote.complete(any())).thenReturn("Remote says hello");
        AiChatServiceImpl remoteService = new AiChatServiceImpl(
                propertyService, propertyRepository, new ChatIntentExtractor(),
                List.of(demoProvider, remote), demoProvider, rateLimitService);
        ReflectionTestUtils.setField(remoteService, "configuredProvider", "openai-compatible");
        ReflectionTestUtils.setField(remoteService, "maxRequests", 20);
        ReflectionTestUtils.setField(remoteService, "windowSeconds", 60L);
        when(rateLimitService.chatKey(userId.toString())).thenReturn("rl:ai-chat:" + userId);
        when(rateLimitService.tryAcquire("rl:ai-chat:" + userId, 20, 60L)).thenReturn(true);
        when(propertyRepository.findDistinctCitiesByStatus(PropertyStatus.ACTIVE))
                .thenReturn(List.of("Goa"));

        AiChatResponse response = remoteService.chat(userId, request("hello"));

        assertThat(response.getReply()).isEqualTo("Remote says hello");
        assertThat(response.isDemoMode()).isFalse();
        assertThat(response.getProvider()).isEqualTo("openai-compatible");
    }

    @Test
    void ollamaAliasResolvesToOpenAiCompatibleProvider() {
        AiChatProvider remote = mock(AiChatProvider.class);
        when(remote.name()).thenReturn("openai-compatible");
        when(remote.complete(any())).thenReturn("ollama reply");
        AiChatServiceImpl ollamaService = new AiChatServiceImpl(
                propertyService, propertyRepository, new ChatIntentExtractor(),
                List.of(demoProvider, remote), demoProvider, rateLimitService);
        ReflectionTestUtils.setField(ollamaService, "configuredProvider", "ollama");
        ReflectionTestUtils.setField(ollamaService, "maxRequests", 20);
        ReflectionTestUtils.setField(ollamaService, "windowSeconds", 60L);
        when(rateLimitService.chatKey(userId.toString())).thenReturn("rl:ai-chat:" + userId);
        when(rateLimitService.tryAcquire("rl:ai-chat:" + userId, 20, 60L)).thenReturn(true);
        when(propertyRepository.findDistinctCitiesByStatus(PropertyStatus.ACTIVE))
                .thenReturn(List.of("Goa"));

        AiChatResponse response = ollamaService.chat(userId, request("hello"));

        assertThat(response.getReply()).isEqualTo("ollama reply");
        assertThat(response.getProvider()).isEqualTo("openai-compatible");
    }

    @Test
    void remoteProviderFailureFallsBackToDemoInsteadOfFailing() {
        AiChatProvider remote = mock(AiChatProvider.class);
        when(remote.name()).thenReturn("openai-compatible");
        when(remote.complete(any())).thenThrow(new AiProviderException("upstream down"));
        AiChatServiceImpl remoteService = new AiChatServiceImpl(
                propertyService, propertyRepository, new ChatIntentExtractor(),
                List.of(demoProvider, remote), demoProvider, rateLimitService);
        ReflectionTestUtils.setField(remoteService, "configuredProvider", "openai-compatible");
        ReflectionTestUtils.setField(remoteService, "maxRequests", 20);
        ReflectionTestUtils.setField(remoteService, "windowSeconds", 60L);
        when(rateLimitService.chatKey(userId.toString())).thenReturn("rl:ai-chat:" + userId);
        when(rateLimitService.tryAcquire("rl:ai-chat:" + userId, 20, 60L)).thenReturn(true);
        when(propertyRepository.findDistinctCitiesByStatus(PropertyStatus.ACTIVE))
                .thenReturn(List.of("Goa"));

        AiChatResponse response = remoteService.chat(userId, request("hello"));

        assertThat(response.isDemoMode()).isTrue();
        assertThat(response.getProvider()).isEqualTo("demo");
        assertThat(response.getReply()).contains("city");
    }

    // ── Additional branches (2026-12-10) ─────────────────────────────────────

    @Test
    void emptyMessageListRejected() {
        var empty = AiChatRequest.builder().messages(List.of()).build();
        assertThatThrownBy(() -> service.chat(userId, empty))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("At least one message");
    }

    @Test
    void lastMessageMustBeFromUser() {
        var assistantLast = AiChatRequest.builder().messages(List.of(
                AiChatMessageRequest.builder().role("user").content("villa in Goa").build(),
                AiChatMessageRequest.builder().role("assistant").content("Sure!").build())).build();

        assertThatThrownBy(() -> service.chat(userId, assistantLast))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("last message must be from the user");
    }

    @Test
    void noMatchesFallsBackToPopularAlternatives() {
        when(rateLimitService.chatKey(userId.toString())).thenReturn("rl:ai-chat:" + userId);
        when(rateLimitService.tryAcquire("rl:ai-chat:" + userId, 20, 60L)).thenReturn(true);
        when(propertyRepository.findDistinctCitiesByStatus(PropertyStatus.ACTIVE)).thenReturn(List.of("Goa"));
        // First (criteria) search: nothing. Second (unconstrained): a villa.
        when(propertyService.searchProperties(any(PropertySearchRequest.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()), new PageImpl<>(List.of(goaVilla())));

        AiChatResponse response = service.chat(userId, request("villa in Goa for 4 guests"));

        assertThat(response.getSuggestions()).isEmpty();
        assertThat(response.getReply()).contains("Widening the search").contains("Sunny Beach Villa");
        verify(propertyService, org.mockito.Mockito.times(2)).searchProperties(any(), any());
    }

    @Test
    void unknownConfiguredProviderFallsBackToDemo() {
        ReflectionTestUtils.setField(service, "configuredProvider", "bogus-provider");
        when(rateLimitService.chatKey(userId.toString())).thenReturn("rl:ai-chat:" + userId);
        when(rateLimitService.tryAcquire("rl:ai-chat:" + userId, 20, 60L)).thenReturn(true);
        when(propertyRepository.findDistinctCitiesByStatus(PropertyStatus.ACTIVE)).thenReturn(List.of("Goa"));

        AiChatResponse response = service.chat(userId, request("hello"));

        assertThat(response.getProvider()).isEqualTo("demo");
        assertThat(response.isDemoMode()).isTrue();
    }

    @Test
    void budgetSearchSortsByPriceAscAndNullTypeMapsToNull() {
        when(rateLimitService.chatKey(userId.toString())).thenReturn("rl:ai-chat:" + userId);
        when(rateLimitService.tryAcquire("rl:ai-chat:" + userId, 20, 60L)).thenReturn(true);
        when(propertyRepository.findDistinctCitiesByStatus(PropertyStatus.ACTIVE)).thenReturn(List.of("Goa"));
        var untyped = PropertySummaryResponse.builder()
                .id(UUID.randomUUID()).title("Mystery Stay").city("Goa")
                .basePricePerNight(100_000L).maxGuests(2).build();
        when(propertyService.searchProperties(any(PropertySearchRequest.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(untyped)));

        AiChatResponse response = service.chat(userId, request("stay in Goa under \u20B95,000"));

        ArgumentCaptor<PropertySearchRequest> captor = ArgumentCaptor.forClass(PropertySearchRequest.class);
        verify(propertyService).searchProperties(captor.capture(), any(Pageable.class));
        assertThat(captor.getValue().getSortBy()).isEqualTo("price_asc");
        assertThat(response.getSuggestions()).hasSize(1);
        assertThat(response.getSuggestions().get(0).getPropertyType()).isNull();
        assertThat(response.getSuggestions().get(0).getTitle()).isEqualTo("Mystery Stay");
    }
}
