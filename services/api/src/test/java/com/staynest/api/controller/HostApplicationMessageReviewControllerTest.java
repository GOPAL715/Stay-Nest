package com.staynest.api.controller;

import com.staynest.api.dto.response.HostApplicationResponse;
import com.staynest.api.dto.response.MessageResponse;
import com.staynest.api.dto.response.ReviewResponse;
import com.staynest.api.enums.HostApplicationStatus;
import com.staynest.api.enums.ReviewerType;
import com.staynest.api.service.HostApplicationService;
import com.staynest.api.service.MessageService;
import com.staynest.api.service.ReviewService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Standalone tests for HostApplication, Message and Review controllers
 * (previously 0 lines covered at HTTP layer).
 */
class HostApplicationMessageReviewControllerTest extends StandaloneControllerTestSupport {

    private final HostApplicationService hostApplicationService = Mockito.mock(HostApplicationService.class);
    private final MessageService messageService = Mockito.mock(MessageService.class);
    private final ReviewService reviewService = Mockito.mock(ReviewService.class);

    private MockMvc hostAppMvc;
    private MockMvc messageMvc;
    private MockMvc reviewMvc;

    private final UUID applicationId = UUID.randomUUID();
    private final UUID bookingId = UUID.randomUUID();
    private final UUID reviewId = UUID.randomUUID();
    private final UUID propertyId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        hostAppMvc = standalone(new HostApplicationController(hostApplicationService));
        messageMvc = standalone(new MessageController(messageService));
        reviewMvc = standalone(new ReviewController(reviewService));
    }

    @Test
    void hostApplicationSubmitListGetApproveReject() throws Exception {
        var app = HostApplicationResponse.builder().id(applicationId).status(HostApplicationStatus.PENDING).build();
        when(hostApplicationService.submitApplication(eq(principal.getId()), any())).thenReturn(app);
        hostAppMvc.perform(post("/api/v1/host-applications").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"motivation\":\"I have a spare room\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.message").value("Application submitted"));

        when(hostApplicationService.listApplications(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(app), PageRequest.of(0, 20), 1));
        hostAppMvc.perform(get("/api/v1/host-applications"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].status").value("PENDING"));

        when(hostApplicationService.getApplicationById(applicationId)).thenReturn(app);
        hostAppMvc.perform(get("/api/v1/host-applications/{id}", applicationId))
                .andExpect(status().isOk());

        var approved = HostApplicationResponse.builder().id(applicationId).status(HostApplicationStatus.APPROVED).build();
        when(hostApplicationService.approveApplication(applicationId, principal.getId())).thenReturn(approved);
        hostAppMvc.perform(patch("/api/v1/host-applications/{id}/approve", applicationId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));

        when(hostApplicationService.rejectApplication(eq(applicationId), any(), eq(principal.getId()))).thenReturn(app);
        hostAppMvc.perform(patch("/api/v1/host-applications/{id}/reject", applicationId)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Incomplete\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Application rejected"));
    }

    @Test
    void messageSendGetConversationMarkRead() throws Exception {
        var sent = MessageResponse.builder().id(UUID.randomUUID()).content("Hello").build();
        when(messageService.sendMessage(eq(bookingId), any(), eq(principal.getId()))).thenReturn(sent);
        messageMvc.perform(post("/api/v1/messages/booking/{id}", bookingId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"Hello\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.content").value("Hello"));

        when(messageService.getConversation(eq(bookingId), eq(principal.getId()), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(sent), PageRequest.of(0, 50), 1));
        messageMvc.perform(get("/api/v1/messages/booking/{id}", bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].content").value("Hello"));
        verify(messageService).getConversation(eq(bookingId), eq(principal.getId()), any(Pageable.class));

        messageMvc.perform(patch("/api/v1/messages/booking/{id}/read", bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Conversation marked as read"));
        verify(messageService).markConversationRead(bookingId, principal.getId());
    }

    @Test
    void reviewSubmitGetListAndHostResponse() throws Exception {
        var review = ReviewResponse.builder().id(reviewId).reviewerType(ReviewerType.GUEST).overallRating(5).build();
        when(reviewService.submitReview(any(), eq(principal.getId()))).thenReturn(review);
        reviewMvc.perform(post("/api/v1/reviews").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId + "\",\"overallRating\":5,\"comment\":\"Great\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.overallRating").value(5));

        when(reviewService.getReviewById(reviewId)).thenReturn(review);
        reviewMvc.perform(get("/api/v1/reviews/{id}", reviewId))
                .andExpect(status().isOk());

        when(reviewService.getPropertyReviews(eq(propertyId), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(review), PageRequest.of(0, 10), 1));
        reviewMvc.perform(get("/api/v1/reviews/property/{id}", propertyId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].reviewerType").value("GUEST"));

        var responded = ReviewResponse.builder().id(reviewId).hostResponse("Thanks!").build();
        when(reviewService.addHostResponse(eq(reviewId), any(), eq(principal.getId()))).thenReturn(responded);
        reviewMvc.perform(post("/api/v1/reviews/{id}/response", reviewId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"response\":\"Thanks!\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hostResponse").value("Thanks!"));
    }
}
