package com.staynest.api.service;

import com.staynest.api.service.impl.EmailServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

/**
 * EmailServiceImpl had no tests (JaCoCo: 28/29 lines missed). Note the
 * production methods are @Async — called directly here they run inline,
 * which is what we assert on: the message that would be handed to the
 * mail sender.
 */
@ExtendWith(MockitoExtension.class)
class EmailServiceImplTest {

    @Mock private JavaMailSender mailSender;

    @InjectMocks
    private EmailServiceImpl emailService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(emailService, "fromAddress", "noreply@staynest.local");
        ReflectionTestUtils.setField(emailService, "baseUrl", "http://localhost:8080");
    }

    private SimpleMailMessage captureSent() {
        ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(captor.capture());
        return captor.getValue();
    }

    @Test
    void otpEmailContainsCodeAndExpiry() {
        emailService.sendOtpEmail("guest@example.com", "482913");

        SimpleMailMessage sent = captureSent();
        assertThat(sent.getTo()).containsExactly("guest@example.com");
        assertThat(sent.getFrom()).isEqualTo("noreply@staynest.local");
        assertThat(sent.getSubject()).contains("verification code");
        assertThat(sent.getText()).contains("482913").contains("10 minutes");
    }

    @Test
    void verificationEmailContainsVerifyUrlWithToken() {
        emailService.sendVerificationEmail("guest@example.com", "tok-123");

        SimpleMailMessage sent = captureSent();
        assertThat(sent.getSubject()).contains("Verify");
        assertThat(sent.getText()).contains("http://localhost:8080/api/v1/auth/verify-email?token=tok-123");
    }

    @Test
    void passwordResetEmailContainsResetUrlWithToken() {
        emailService.sendPasswordResetEmail("guest@example.com", "rst-456");

        SimpleMailMessage sent = captureSent();
        assertThat(sent.getSubject()).contains("Reset");
        assertThat(sent.getText()).contains("http://localhost:8080/api/v1/auth/reset-password?token=rst-456");
        assertThat(sent.getText()).contains("1 hour");
    }

    @Test
    void genericEmailSendsAsIs() {
        emailService.sendGenericEmail("host@example.com", "Approved", "Your listing is live");

        SimpleMailMessage sent = captureSent();
        assertThat(sent.getSubject()).isEqualTo("Approved");
        assertThat(sent.getText()).isEqualTo("Your listing is live");
    }

    @Test
    void mailFailureIsSwallowedNotPropagated() {
        // Callers (registration, moderation) must never fail because SMTP
        // is down — sendGenericEmail logs and swallows.
        doThrow(new RuntimeException("SMTP connection refused")).when(mailSender).send(org.mockito.ArgumentMatchers.any(SimpleMailMessage.class));

        assertThatCode(() -> emailService.sendGenericEmail("guest@example.com", "Hi", "Body"))
                .doesNotThrowAnyException();
    }
}
