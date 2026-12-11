package com.staynest.api.service;

import com.staynest.api.dto.request.ModerationActionRequest;
import com.staynest.api.dto.request.SubmitHostApplicationRequest;
import com.staynest.api.dto.response.HostApplicationResponse;
import com.staynest.api.dto.response.UserResponse;
import com.staynest.api.entity.HostApplication;
import com.staynest.api.entity.User;
import com.staynest.api.enums.HostApplicationStatus;
import com.staynest.api.enums.UserRole;
import com.staynest.api.exception.BusinessRuleException;
import com.staynest.api.exception.ResourceNotFoundException;
import com.staynest.api.mapper.UserMapper;
import com.staynest.api.repository.HostApplicationRepository;
import com.staynest.api.repository.UserRepository;
import com.staynest.api.service.impl.HostApplicationServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * HostApplicationServiceImpl had no tests (JaCoCo: 59/60 lines missed).
 */
@ExtendWith(MockitoExtension.class)
class HostApplicationServiceImplTest {

    @Mock private HostApplicationRepository hostApplicationRepository;
    @Mock private UserRepository userRepository;
    @Mock private UserMapper userMapper;
    @Mock private EmailService emailService;

    @InjectMocks
    private HostApplicationServiceImpl service;

    private User applicant;
    private User admin;

    @BeforeEach
    void setUp() {
        applicant = user("applicant@example.com", "Asha", "Applicant", UserRole.GUEST);
        admin = user("admin@example.com", "Adam", "Admin", UserRole.SUPER_ADMIN);
        // UserMapper is mocked; return a response carrying the user's email.
        // Lenient: error-path tests throw before any mapping happens.
        org.mockito.Mockito.lenient().when(userMapper.toUserResponse(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            return UserResponse.builder().id(u.getId()).email(u.getEmail()).build();
        });
    }

    private User user(String email, String first, String last, UserRole role) {
        User u = User.builder()
                .email(email).passwordHash("hash").firstName(first).lastName(last).role(role)
                .build();
        u.setId(UUID.randomUUID());
        return u;
    }

    private HostApplication pendingApplication() {
        HostApplication app = HostApplication.builder()
                .applicant(applicant)
                .status(HostApplicationStatus.PENDING)
                .motivation("I have a spare room")
                .build();
        app.setId(UUID.randomUUID());
        return app;
    }

    @Test
    void submitApplication_createsPendingApplication() {
        when(hostApplicationRepository.existsByApplicantId(applicant.getId())).thenReturn(false);
        when(userRepository.findById(applicant.getId())).thenReturn(Optional.of(applicant));

        HostApplicationResponse response = service.submitApplication(
                applicant.getId(), new SubmitHostApplicationRequest("I have a spare room"));

        assertThat(response.getStatus()).isEqualTo(HostApplicationStatus.PENDING);
        assertThat(response.getApplicant().getEmail()).isEqualTo("applicant@example.com");
        assertThat(response.getReviewedBy()).isNull();

        ArgumentCaptor<HostApplication> captor = ArgumentCaptor.forClass(HostApplication.class);
        verify(hostApplicationRepository).save(captor.capture());
        assertThat(captor.getValue().getMotivation()).isEqualTo("I have a spare room");
    }

    @Test
    void submitApplication_duplicate_throwsBusinessRule() {
        when(hostApplicationRepository.existsByApplicantId(applicant.getId())).thenReturn(true);

        assertThrows(BusinessRuleException.class, () -> service.submitApplication(
                applicant.getId(), new SubmitHostApplicationRequest("Again")));
        verify(userRepository, never()).findById(any());
    }

    @Test
    void submitApplication_unknownUser_throwsNotFound() {
        when(hostApplicationRepository.existsByApplicantId(any())).thenReturn(false);
        when(userRepository.findById(any())).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.submitApplication(
                applicant.getId(), new SubmitHostApplicationRequest("Motivation")));
    }

    @Test
    void submitApplication_existingHost_throwsBusinessRule() {
        applicant.updateRole(UserRole.HOST);
        when(hostApplicationRepository.existsByApplicantId(applicant.getId())).thenReturn(false);
        when(userRepository.findById(applicant.getId())).thenReturn(Optional.of(applicant));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> service.submitApplication(
                applicant.getId(), new SubmitHostApplicationRequest("Motivation")));
        assertThat(ex.getMessage()).contains("already a host");
    }

    @Test
    void approveApplication_upgradesRoleAndEmailsApplicant() {
        HostApplication app = pendingApplication();
        when(hostApplicationRepository.findById(app.getId())).thenReturn(Optional.of(app));
        when(userRepository.findById(admin.getId())).thenReturn(Optional.of(admin));

        HostApplicationResponse response = service.approveApplication(app.getId(), admin.getId());

        assertThat(response.getStatus()).isEqualTo(HostApplicationStatus.APPROVED);
        assertThat(response.getReviewedBy().getEmail()).isEqualTo("admin@example.com");
        assertThat(response.getReviewedAt()).isNotNull();
        assertThat(applicant.getRole()).isEqualTo(UserRole.HOST);
        verify(userRepository).save(applicant);
        verify(emailService).sendGenericEmail(
                org.mockito.ArgumentMatchers.eq("applicant@example.com"),
                contains("approved"),
                contains("Asha"));
    }

    @Test
    void approveApplication_nonPending_throwsBusinessRule() {
        HostApplication app = pendingApplication();
        app.approve(admin);
        when(hostApplicationRepository.findById(app.getId())).thenReturn(Optional.of(app));

        assertThrows(BusinessRuleException.class,
                () -> service.approveApplication(app.getId(), admin.getId()));
        verify(emailService, never()).sendGenericEmail(any(), any(), any());
    }

    @Test
    void approveApplication_unknownAdmin_throwsNotFound() {
        HostApplication app = pendingApplication();
        when(hostApplicationRepository.findById(app.getId())).thenReturn(Optional.of(app));
        when(userRepository.findById(admin.getId())).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> service.approveApplication(app.getId(), admin.getId()));
    }

    @Test
    void rejectApplication_recordsReasonAndEmails() {
        HostApplication app = pendingApplication();
        when(hostApplicationRepository.findById(app.getId())).thenReturn(Optional.of(app));
        when(userRepository.findById(admin.getId())).thenReturn(Optional.of(admin));
        ModerationActionRequest request = ModerationActionRequest.builder().reason("Incomplete ID proof").build();

        HostApplicationResponse response = service.rejectApplication(app.getId(), request, admin.getId());

        assertThat(response.getStatus()).isEqualTo(HostApplicationStatus.REJECTED);
        assertThat(response.getReviewNotes()).isEqualTo("Incomplete ID proof");
        assertThat(applicant.getRole()).isEqualTo(UserRole.GUEST);
        verify(emailService).sendGenericEmail(
                org.mockito.ArgumentMatchers.eq("applicant@example.com"),
                contains("host application"),
                contains("not approved"));
    }

    @Test
    void rejectApplication_nonPending_throwsBusinessRule() {
        HostApplication app = pendingApplication();
        app.reject(admin, "No");
        when(hostApplicationRepository.findById(app.getId())).thenReturn(Optional.of(app));

        assertThrows(BusinessRuleException.class, () -> service.rejectApplication(
                app.getId(), ModerationActionRequest.builder().reason("No").build(), admin.getId()));
    }

    @Test
    void rejectApplication_unknownAdmin_throwsNotFound() {
        HostApplication app = pendingApplication();
        when(hostApplicationRepository.findById(app.getId())).thenReturn(Optional.of(app));
        when(userRepository.findById(any())).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.rejectApplication(
                app.getId(), ModerationActionRequest.builder().reason("No").build(), admin.getId()));
    }

    @Test
    void getApplicationById_unknown_throwsNotFound() {
        when(hostApplicationRepository.findById(any())).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.getApplicationById(UUID.randomUUID()));
    }

    @Test
    void listApplications_mapsAll() {
        HostApplication app = pendingApplication();
        PageRequest pageable = PageRequest.of(0, 5);
        when(hostApplicationRepository.findAll(pageable)).thenReturn(new PageImpl<>(List.of(app), pageable, 1));

        assertThat(service.listApplications(pageable).getContent()).hasSize(1);
    }

    @Test
    void getApplicationById_foundReturnsMapped() {
        HostApplication app = pendingApplication();
        when(hostApplicationRepository.findById(app.getId())).thenReturn(Optional.of(app));

        var response = service.getApplicationById(app.getId());

        assertThat(response.getId()).isEqualTo(app.getId());
        assertThat(response.getStatus()).isEqualTo(HostApplicationStatus.PENDING);
        assertThat(response.getMotivation()).isEqualTo("I have a spare room");
    }
}
