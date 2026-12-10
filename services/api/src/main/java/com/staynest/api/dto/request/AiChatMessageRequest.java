package com.staynest.api.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Builder
@AllArgsConstructor
@NoArgsConstructor
@Schema(description = "One turn of an AI concierge conversation")
public class AiChatMessageRequest {

    @NotBlank(message = "Role is required")
    @Pattern(regexp = "user|assistant|system", message = "Role must be user, assistant or system")
    @Schema(description = "Speaker role", example = "user")
    private String role;

    @NotBlank(message = "Message content is required")
    @Size(max = 2000, message = "Message content must be at most 2000 characters")
    @Schema(description = "Message text", example = "Find a villa in Goa under ₹5,000 for 4 guests")
    private String content;
}
