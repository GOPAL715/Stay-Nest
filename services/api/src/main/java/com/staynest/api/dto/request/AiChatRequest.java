package com.staynest.api.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.List;

@Getter
@Builder
@AllArgsConstructor
@NoArgsConstructor
@Schema(description = "AI concierge chat request. The last message must be from the user.")
public class AiChatRequest {

    @NotEmpty(message = "At least one message is required")
    @Size(max = 21, message = "Conversation history is limited to 21 messages")
    @Schema(description = "Conversation turns, oldest first; the final turn is the user's new message")
    private List<@Valid AiChatMessageRequest> messages;
}
