package com.staynest.api.service;

import com.staynest.api.dto.request.*;
import com.staynest.api.dto.response.AuthResponse;

public interface AuthService {

    AuthSession register(RegisterRequest request);

    void verifyEmail(String token);

    void verifyOtp(VerifyOtpRequest request);

    void resendOtp(String email);

    AuthSession login(LoginRequest request);

    AuthSession refreshToken(String refreshToken);

    void logout(String refreshToken);

    void forgotPassword(ForgotPasswordRequest request);

    void resetPassword(ResetPasswordRequest request);
}
