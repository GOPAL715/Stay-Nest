package com.staynest.api.service;

import com.staynest.api.dto.request.SendMessageRequest;
import com.staynest.api.dto.response.MessageResponse;
import com.staynest.api.entity.Booking;
import com.staynest.api.entity.Message;
import com.staynest.api.entity.User;
import com.staynest.api.enums.UserRole;
import com.staynest.api.exception.ResourceNotFoundException;
import com.staynest.api.repository.BookingRepository;
import com.staynest.api.repository.MessageRepository;
import com.staynest.api.repository.UserRepository;
import com.staynest.api.service.impl.MessageServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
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
 * MessageServiceImpl had no tests (JaCoCo: 40/41 lines missed).
 */
@ExtendWith(MockitoExtension.class)
class MessageServiceImplTest {

    @Mock private MessageRepository messageRepository;
    @Mock private BookingRepository bookingRepository;
    @Mock private UserRepository userRepository;

    @InjectMocks
    private MessageServiceImpl service;

    private User guest;
    private User host;
    private Booking booking;

    @BeforeEach
    void setUp() {
        guest = user("Gita", "Guest");
        host = user("Hari", "Host");
        booking = Booking.builder().guest(guest).host(host).build();
        booking.setId(UUID.randomUUID());
    }

    private User user(String first, String last) {
        User u = User.builder()
                .email(first.toLowerCase() + "@example.com")
                .passwordHash("hash")
                .firstName(first)
                .lastName(last)
                .role(UserRole.GUEST)
                .build();
        u.setId(UUID.randomUUID());
        return u;
    }

    private Message messageFrom(User sender, String content) {
        Message m = Message.builder().booking(booking).sender(sender).content(content).read(false).build();
        m.setId(UUID.randomUUID());
        return m;
    }

    @Test
    void guestCanSendMessage() {
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(userRepository.findById(guest.getId())).thenReturn(Optional.of(guest));

        MessageResponse response = service.sendMessage(
                booking.getId(), new SendMessageRequest("Hello host!"), guest.getId());

        assertThat(response.getSenderName()).isEqualTo("Gita Guest");
        assertThat(response.getContent()).isEqualTo("Hello host!");
        assertThat(response.getBookingId()).isEqualTo(booking.getId());
        assertThat(response.isRead()).isFalse();

        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(messageRepository).save(captor.capture());
        assertThat(captor.getValue().getSender()).isEqualTo(guest);
    }

    @Test
    void hostCanSendMessage() {
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(userRepository.findById(host.getId())).thenReturn(Optional.of(host));

        MessageResponse response = service.sendMessage(
                booking.getId(), new SendMessageRequest("Welcome!"), host.getId());

        assertThat(response.getSenderId()).isEqualTo(host.getId());
    }

    @Test
    void sendMessage_unknownBooking_throwsNotFound() {
        when(bookingRepository.findById(any())).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.sendMessage(
                booking.getId(), new SendMessageRequest("Hi"), guest.getId()));
        verify(messageRepository, never()).save(any());
    }

    @Test
    void sendMessage_nonParticipant_throwsAccessDenied() {
        User outsider = user("Otto", "Outsider");
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(AccessDeniedException.class, () -> service.sendMessage(
                booking.getId(), new SendMessageRequest("Hi"), outsider.getId()));
        verify(userRepository, never()).findById(any());
    }

    @Test
    void sendMessage_participantButUserRowMissing_throwsNotFound() {
        // Participant id on the booking, but no such row in the user repo —
        // the defensive second lookup must still fail clearly.
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(userRepository.findById(guest.getId())).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.sendMessage(
                booking.getId(), new SendMessageRequest("Hi"), guest.getId()));
    }

    @Test
    void getConversation_participantGetsMessagesInOrder() {
        Message m1 = messageFrom(guest, "First");
        Message m2 = messageFrom(host, "Second");
        PageRequest pageable = PageRequest.of(0, 20);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(messageRepository.findByBookingIdOrderByCreatedAtAsc(booking.getId(), pageable))
                .thenReturn(new PageImpl<>(List.of(m1, m2), pageable, 2));

        var result = service.getConversation(booking.getId(), host.getId(), pageable);

        assertThat(result.getContent()).extracting(MessageResponse::getContent)
                .containsExactly("First", "Second");
    }

    @Test
    void getConversation_nonParticipant_throwsAccessDenied() {
        User outsider = user("Otto", "Outsider");
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(AccessDeniedException.class,
                () -> service.getConversation(booking.getId(), outsider.getId(), PageRequest.of(0, 20)));
    }

    @Test
    void getConversation_unknownBooking_throwsNotFound() {
        when(bookingRepository.findById(any())).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> service.getConversation(booking.getId(), guest.getId(), PageRequest.of(0, 20)));
    }

    @Test
    void markConversationRead_marksOnlyOthersUnreadMessages() {
        Message fromHost = messageFrom(host, "From host");
        when(messageRepository.findByBookingIdAndReadFalseAndSenderIdNot(booking.getId(), guest.getId()))
                .thenReturn(List.of(fromHost));

        service.markConversationRead(booking.getId(), guest.getId());

        assertThat(fromHost.isRead()).isTrue();
        assertThat(fromHost.getReadAt()).isNotNull();
        verify(messageRepository).saveAll(List.of(fromHost));
    }

    @Test
    void markConversationRead_nothingUnread_stillSavesEmptyList() {
        when(messageRepository.findByBookingIdAndReadFalseAndSenderIdNot(booking.getId(), guest.getId()))
                .thenReturn(List.of());

        service.markConversationRead(booking.getId(), guest.getId());

        verify(messageRepository).saveAll(List.of());
    }
}
