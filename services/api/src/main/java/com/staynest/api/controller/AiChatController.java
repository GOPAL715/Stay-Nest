package com.staynest.api.controller;

import com.staynest.api.dto.request.AiChatRequest;
import com.staynest.api.dto.response.AiChatResponse;
import com.staynest.api.entity.User;
import com.staynest.api.service.AiChatService;
import com.staynest.api.util.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ai")
@RequiredArgsConstructor
@Tag(name = "AI Concierge", description = "Chat assistant grounded in live property search")
@SecurityRequirement(name = "bearerAuth")
public class AiChatController {

    private final AiChatService aiChatService;

    @PostMapping("/chat")
    @Operation(summary = "Send one concierge conversation turn",
            description = "Returns a reply plus property suggestions matched from the latest "
                    + "message's city/guests/budget/type. Authenticated; rate limited per user.")
    public ResponseEntity<ApiResponse<AiChatResponse>> chat(
            @Valid @RequestBody AiChatRequest request,
            @AuthenticationPrincipal User currentUser,
            HttpServletRequest httpRequest) {
        AiChatResponse reply = aiChatService.chat(currentUser.getId(), request);
        return ResponseEntity.ok(ApiResponse.success(reply, "AI reply", httpRequest.getRequestURI()));
    }
}
