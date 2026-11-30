package com.insurance.insurancemgmt.authentication;

import com.insurance.insurancemgmt.authentication.dto.AccountVerifyRequest;
import com.insurance.insurancemgmt.authentication.dto.LoginRequest;
import com.insurance.insurancemgmt.authentication.dto.OtpRequest;
import com.insurance.insurancemgmt.authentication.dto.OtpSentResponse;
import com.insurance.insurancemgmt.authentication.dto.OtpVerifyRequest;
import com.insurance.insurancemgmt.authentication.dto.RegisterRequest;
import com.insurance.insurancemgmt.common.dto.ApiResponse;
import com.insurance.insurancemgmt.common.dto.AuthResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    // ---- Sign-up: the account is only created once the OTP is verified ----

    @PostMapping("/register")
    public ResponseEntity<ApiResponse<OtpSentResponse>> register(@RequestBody @Valid RegisterRequest request) {
        OtpSentResponse response = authService.register(request);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.success("OTP sent. Verify your email and phone to finish creating your account.",
                        response));
    }

    @PostMapping("/register/verify")
    public ResponseEntity<ApiResponse<AuthResponse>> verifyRegistration(@RequestBody @Valid OtpVerifyRequest request) {
        AuthResponse response = authService.verifyRegistration(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Customer registered successfully", response));
    }

    @PostMapping("/register/resend-otp")
    public ResponseEntity<ApiResponse<OtpSentResponse>> resendRegistrationOtp(@RequestBody @Valid OtpRequest request) {
        OtpSentResponse response = authService.resendRegistrationOtp(request.email());
        return ResponseEntity.ok(ApiResponse.success("OTP resent successfully", response));
    }

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<AuthResponse>> login(@RequestBody @Valid LoginRequest request) {
        AuthResponse response = authService.login(request);
        return ResponseEntity.ok(ApiResponse.success("Login successful", response));
    }

    // ---- Existing accounts: verify after signing in (requires a JWT) ----

    @PostMapping("/verification/send-otp")
    public ResponseEntity<ApiResponse<OtpSentResponse>> sendAccountOtp(Authentication authentication) {
        OtpSentResponse response = authService.sendAccountVerificationOtp(authentication.getName());
        return ResponseEntity.ok(ApiResponse.success("OTP sent to email and mobile number", response));
    }

    @PostMapping("/verification/verify-otp")
    public ResponseEntity<ApiResponse<AuthResponse>> verifyAccount(Authentication authentication,
                                                                   @RequestBody @Valid AccountVerifyRequest request) {
        AuthResponse response = authService.verifyAccount(authentication.getName(), request.otpCode());
        return ResponseEntity.ok(ApiResponse.success("Email and phone verified successfully", response));
    }
}
