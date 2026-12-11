package com.staynest.api.service;

import com.staynest.api.dto.request.HostResponseRequest;
import com.staynest.api.dto.request.SubmitReviewRequest;
import com.staynest.api.dto.response.ReviewResponse;
import com.staynest.api.entity.Booking;
import com.staynest.api.entity.Property;
import com.staynest.api.entity.Review;
import com.staynest.api.entity.User;
import com.staynest.api.enums.BookingStatus;
import com.staynest.api.enums.ReviewerType;
import com.staynest.api.enums.UserRole;
import com.staynest.api.exception.BusinessRuleException;
import com.staynest.api.exception.ResourceNotFoundException;
import com.staynest.api.repository.BookingRepository;
import com.staynest.api.repository.ReviewRepository;
import com.staynest.api.repository.UserRepository;
import com.staynest.api.service.impl.ReviewServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ReviewServiceImpl had no tests at all (JaCoCo: 80/81 lines missed), so
 * this covers the double-blind publish rule, participant checks, duplicate
 * prevention and the host-response flow.
 */
@ExtendWith(MockitoExtension.class)
class ReviewServiceImplTest {

    @Mock private ReviewRepository reviewRepository;
    @Mock private BookingRepository bookingRepository;
    @Mock private UserRepository userRepository;

    @InjectMocks
    private ReviewServiceImpl reviewService;

    private User guest;
    private User host;
    private Property property;
    private Booking completedBooking;

    @BeforeEach
    void setUp() {
        guest = user(1, "Gita", "Guest", UserRole.GUEST);
        host = user(2, "Hari", "Host", UserRole.HOST);
        property = Property.builder().host(host).title("Villa").build();
        property.setId(UUID.randomUUID());
        completedBooking = Booking.builder()
                .property(property).guest(guest).host(host)
                .status(BookingStatus.COMPLETED)
                .build();
        completedBooking.setId(UUID.randomUUID());
    }

    private User user(int n, String first, String last, UserRole role) {
        User u = User.builder()
                .email("user" + n + "@example.com")
                .passwordHash("hash")
                .firstName(first)
                .lastName(last)
                .role(role)
                .build();
        u.setId(UUID.randomUUID());
        return u;
    }

    private SubmitReviewRequest request(UUID bookingId) {
        return SubmitReviewRequest.builder()
                .bookingId(bookingId)
                .overallRating(5)
                .cleanlinessRating(5)
                .comment("Wonderful stay")
                .build();
    }

    private Review savedReview(User reviewer, User reviewee, ReviewerType type) {
        Review r = Review.builder()
                .booking(completedBooking)
                .property(property)
                .reviewer(reviewer)
                .reviewee(reviewee)
                .reviewerType(type)
                .overallRating(4)
                .published(false)
                .build();
        r.setId(UUID.randomUUID());
        return r;
    }

    @Test
    void guestReview_isBlindUntilHostAlsoReviews() {
        when(userRepository.findById(guest.getId())).thenReturn(Optional.of(guest));
        when(bookingRepository.findById(completedBooking.getId())).thenReturn(Optional.of(completedBooking));
        when(reviewRepository.existsByBookingIdAndReviewerType(completedBooking.getId(), ReviewerType.GUEST))
                .thenReturn(false);
        when(reviewRepository.findByBookingIdAndReviewerType(completedBooking.getId(), ReviewerType.HOST))
                .thenReturn(Optional.empty());

        ReviewResponse response = reviewService.submitReview(request(completedBooking.getId()), guest.getId());

        assertThat(response.getReviewerType()).isEqualTo(ReviewerType.GUEST);
        assertThat(response.getReviewerName()).isEqualTo("Gita Guest");
        assertThat(response.getOverallRating()).isEqualTo(5);
        assertThat(response.isPublished()).isFalse();

        ArgumentCaptor<Review> captor = ArgumentCaptor.forClass(Review.class);
        // The service saves the new review, then saves it again after the
        // (empty) counterpart check — both captures are the same instance.
        verify(reviewRepository, org.mockito.Mockito.times(2)).save(captor.capture());
        assertThat(captor.getValue().getReviewee()).isEqualTo(host);
        assertThat(captor.getValue().getProperty()).isEqualTo(property);
    }

    @Test
    void hostReview_publishesBothWhenGuestAlreadyReviewed() {
        when(userRepository.findById(host.getId())).thenReturn(Optional.of(host));
        when(bookingRepository.findById(completedBooking.getId())).thenReturn(Optional.of(completedBooking));
        when(reviewRepository.existsByBookingIdAndReviewerType(completedBooking.getId(), ReviewerType.HOST))
                .thenReturn(false);
        Review counterpart = savedReview(guest, host, ReviewerType.GUEST);
        when(reviewRepository.findByBookingIdAndReviewerType(completedBooking.getId(), ReviewerType.GUEST))
                .thenReturn(Optional.of(counterpart));

        ReviewResponse response = reviewService.submitReview(request(completedBooking.getId()), host.getId());

        assertThat(response.getReviewerType()).isEqualTo(ReviewerType.HOST);
        assertThat(response.isPublished()).isTrue();
        assertThat(counterpart.isPublished()).isTrue();
    }

    @Test
    void submitReview_unknownReviewer_throwsNotFound() {
        when(userRepository.findById(any())).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> reviewService.submitReview(request(completedBooking.getId()), guest.getId()));
        verify(bookingRepository, never()).findById(any());
    }

    @Test
    void submitReview_unknownBooking_throwsNotFound() {
        when(userRepository.findById(guest.getId())).thenReturn(Optional.of(guest));
        when(bookingRepository.findById(any())).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> reviewService.submitReview(request(completedBooking.getId()), guest.getId()));
    }

    @Test
    void submitReview_nonCompletedBooking_throwsBusinessRule() {
        Booking pending = Booking.builder()
                .property(property).guest(guest).host(host).status(BookingStatus.CONFIRMED).build();
        pending.setId(UUID.randomUUID());
        when(userRepository.findById(guest.getId())).thenReturn(Optional.of(guest));
        when(bookingRepository.findById(pending.getId())).thenReturn(Optional.of(pending));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> reviewService.submitReview(request(pending.getId()), guest.getId()));
        assertThat(ex.getMessage()).contains("completed bookings");
    }

    @Test
    void submitReview_nonParticipant_throwsAccessDenied() {
        User outsider = user(3, "Otto", "Outsider", UserRole.GUEST);
        when(userRepository.findById(outsider.getId())).thenReturn(Optional.of(outsider));
        when(bookingRepository.findById(completedBooking.getId())).thenReturn(Optional.of(completedBooking));

        assertThrows(AccessDeniedException.class,
                () -> reviewService.submitReview(request(completedBooking.getId()), outsider.getId()));
    }

    @Test
    void submitReview_duplicateForSameType_throwsBusinessRule() {
        when(userRepository.findById(guest.getId())).thenReturn(Optional.of(guest));
        when(bookingRepository.findById(completedBooking.getId())).thenReturn(Optional.of(completedBooking));
        when(reviewRepository.existsByBookingIdAndReviewerType(completedBooking.getId(), ReviewerType.GUEST))
                .thenReturn(true);

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> reviewService.submitReview(request(completedBooking.getId()), guest.getId()));
        assertThat(ex.getMessage()).contains("already submitted");
        verify(reviewRepository, never()).save(any());
    }

    @Test
    void addHostResponse_byReviewee_savesResponse() {
        Review review = savedReview(guest, host, ReviewerType.GUEST);
        when(reviewRepository.findById(review.getId())).thenReturn(Optional.of(review));

        ReviewResponse response = reviewService.addHostResponse(
                review.getId(), new HostResponseRequest("Thanks for staying!"), host.getId());

        assertThat(response.getHostResponse()).isEqualTo("Thanks for staying!");
        assertThat(response.getHostResponseAt()).isNotNull();
        verify(reviewRepository).save(review);
    }

    @Test
    void addHostResponse_byNonReviewee_throwsAccessDenied() {
        Review review = savedReview(guest, host, ReviewerType.GUEST);
        when(reviewRepository.findById(review.getId())).thenReturn(Optional.of(review));

        assertThrows(AccessDeniedException.class,
                () -> reviewService.addHostResponse(review.getId(), new HostResponseRequest("Hi"), guest.getId()));
    }

    @Test
    void addHostResponse_whenResponseExists_throwsBusinessRule() {
        Review review = savedReview(guest, host, ReviewerType.GUEST);
        review.addHostResponse("First response");
        when(reviewRepository.findById(review.getId())).thenReturn(Optional.of(review));

        assertThrows(BusinessRuleException.class,
                () -> reviewService.addHostResponse(review.getId(), new HostResponseRequest("Second"), host.getId()));
    }

    @Test
    void addHostResponse_unknownReview_throwsNotFound() {
        when(reviewRepository.findById(any())).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> reviewService.addHostResponse(UUID.randomUUID(), new HostResponseRequest("Hi"), host.getId()));
    }

    @Test
    void getPropertyReviews_mapsPublishedReviews() {
        Review review = savedReview(guest, host, ReviewerType.GUEST);
        review.publish();
        PageRequest pageable = PageRequest.of(0, 10);
        when(reviewRepository.findByPropertyIdAndPublishedTrueOrderByCreatedAtDesc(property.getId(), pageable))
                .thenReturn(new PageImpl<>(List.of(review), pageable, 1));

        Page<ReviewResponse> result = reviewService.getPropertyReviews(property.getId(), pageable);

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).getPropertyId()).isEqualTo(property.getId());
        assertThat(result.getContent().get(0).getBookingId()).isEqualTo(completedBooking.getId());
        assertThat(result.getContent().get(0).isPublished()).isTrue();
    }

    @Test
    void getReviewById_unknown_throwsNotFound() {
        when(reviewRepository.findById(any())).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> reviewService.getReviewById(UUID.randomUUID()));
    }

    @Test
    void getReviewById_foundReturnsMappedReview() {
        Review review = savedReview(guest, host, ReviewerType.GUEST);
        when(reviewRepository.findById(review.getId())).thenReturn(Optional.of(review));

        var response = reviewService.getReviewById(review.getId());

        assertThat(response.getId()).isEqualTo(review.getId());
        assertThat(response.getReviewerName()).isEqualTo("Gita Guest");
        assertThat(response.getBookingId()).isEqualTo(completedBooking.getId());
    }
}
