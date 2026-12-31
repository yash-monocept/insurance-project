package com.insurance.insurancemgmt.authentication;

import com.insurance.insurancemgmt.authentication.dto.LoginRequest;
import com.insurance.insurancemgmt.authentication.dto.OtpSentResponse;
import com.insurance.insurancemgmt.authentication.dto.OtpVerifyRequest;
import com.insurance.insurancemgmt.authentication.dto.RegisterRequest;
import com.insurance.insurancemgmt.common.dto.AuthResponse;
import com.insurance.insurancemgmt.common.exception.BusinessException;
import com.insurance.insurancemgmt.common.exception.DuplicateResourceException;
import com.insurance.insurancemgmt.common.exception.ResourceNotFoundException;
import com.insurance.insurancemgmt.customer.Customer;
import com.insurance.insurancemgmt.customer.CustomerRepository;
import com.insurance.insurancemgmt.security.JwtUtil;
import com.insurance.insurancemgmt.security.UserPrincipal;
import com.insurance.insurancemgmt.user.User;
import com.insurance.insurancemgmt.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.concurrent.ConcurrentHashMap;

@Service
@Transactional
public class AuthServiceImpl implements AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthServiceImpl.class);

    /** How long a sign-up waits for its OTP before the details are forgotten. */
    private static final int PENDING_REGISTRATION_MINUTES = 30;

    /**
     * Sign-ups that have not been confirmed with an OTP yet. No user row exists
     * until the code is verified, so unverified sign-ups can never log in.
     * Password is already hashed.
     */
    private record PendingRegistration(String fullName, String email, String passwordHash,
                                       String mobileNumber, LocalDateTime createdAt) {}

    private final ConcurrentHashMap<String, PendingRegistration> pendingRegistrations = new ConcurrentHashMap<>();

    private final UserRepository userRepository;
    private final CustomerRepository customerRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final JwtUtil jwtUtil;
    private final OtpService otpService;

    public AuthServiceImpl(UserRepository userRepository,
                           CustomerRepository customerRepository,
                           PasswordEncoder passwordEncoder,
                           AuthenticationManager authenticationManager,
                           JwtUtil jwtUtil,
                           OtpService otpService) {
        this.userRepository = userRepository;
        this.customerRepository = customerRepository;
        this.passwordEncoder = passwordEncoder;
        this.authenticationManager = authenticationManager;
        this.jwtUtil = jwtUtil;
        this.otpService = otpService;
    }

    // ---------------------------------------------------------------- sign-up

    /** Step 1 of sign-up: validate, remember the details, and send an OTP. */
    @Override
    public OtpSentResponse register(RegisterRequest request) {
        String email = User.normalizeEmail(request.email());
        requireUniqueContacts(email, request.mobileNumber());
        purgeStalePendingRegistrations();

        // Starting over (e.g. a typo in the mobile number) replaces the earlier attempt.
        otpService.discard(OtpService.Purpose.REGISTRATION, email);
        pendingRegistrations.put(pendingKey(email), new PendingRegistration(
                request.fullName(),
                email,
                passwordEncoder.encode(request.password()),
                request.mobileNumber(),
                LocalDateTime.now()));

        log.info("Registration pending OTP verification: email={}", email);
        return otpService.generateAndSend(OtpService.Purpose.REGISTRATION, email, request.mobileNumber());
    }

    /** Step 2 of sign-up: check the OTP, then create the (already verified) account. */
    @Override
    public AuthResponse verifyRegistration(OtpVerifyRequest request) {
        PendingRegistration pending = findPending(request.email());

        otpService.verify(OtpService.Purpose.REGISTRATION, request.email(), request.otpCode());

        // Someone may have claimed the email or mobile while this sign-up was waiting.
        requireUniqueContacts(pending.email(), pending.mobileNumber());

        User user = new User();
        user.setFullName(pending.fullName());
        user.setEmail(pending.email());
        user.setPassword(pending.passwordHash());
        user.setMobileNumber(pending.mobileNumber());
        user.setRole(User.Role.CUSTOMER);
        user.setActive(true);
        user.setEmailVerified(true);
        user.setPhoneVerified(true);
        user = userRepository.save(user);

        // Every customer account needs a matching profile row, otherwise all
        // /api/*/me endpoints would return 404 for this user.
        Customer customer = new Customer();
        customer.setUser(user);
        customerRepository.save(customer);

        pendingRegistrations.remove(pendingKey(request.email()));
        log.info("Customer registered and verified: email={}", user.getEmail());
        return generateAuthResponse(user);
    }

    @Override
    public OtpSentResponse resendRegistrationOtp(String email) {
        PendingRegistration pending = findPending(email);
        return otpService.generateAndSend(OtpService.Purpose.REGISTRATION, pending.email(), pending.mobileNumber());
    }

    // ---------------------------------------------------------------- sign-in

    /**
     * Accepts either the registered email address or the registered mobile
     * number. Unverified accounts are not signed in: an OTP is sent and the
     * caller must complete {@link #verifyAccount(String, String, String)} first.
     */
    @Override
    public AuthResponse login(LoginRequest request) {
        authenticate(request.identifier(), request.password());

        User user = resolveUser(request.identifier());
        if (Boolean.FALSE.equals(user.getActive())) {
            throw new BusinessException(
                    "Account is inactive. Please contact admin.", "INACTIVE_USER", 401);
        }

        if (!isVerified(user)) {
            sendAccountOtpIgnoringCooldown(user);
            throw new BusinessException(
                    "Your account is not verified yet. We sent a 6-digit code to your email address.",
                    "ACCOUNT_NOT_VERIFIED", 403);
        }

        log.info("Login successful: identifier={} email={} role={}",
                request.identifier(), user.getEmail(), user.getRole());
        return generateAuthResponse(user);
    }

    // ---------------------------------------------------------------- existing accounts

    /** Sends an OTP to an unverified account after checking the password again. */
    @Override
    public OtpSentResponse sendAccountVerificationOtp(String identifier, String password) {
        authenticate(identifier, password);
        User user = resolveUser(identifier);
        if (isVerified(user)) {
            throw new BusinessException("Account is already verified", "ALREADY_VERIFIED", 400);
        }
        return otpService.generateAndSend(OtpService.Purpose.ACCOUNT_VERIFICATION,
                user.getEmail(), user.getMobileNumber());
    }

    /** Marks an unverified account as verified, then signs it in. */
    @Override
    public AuthResponse verifyAccount(String identifier, String password, String otpCode) {
        authenticate(identifier, password);
        User user = resolveUser(identifier);
        if (isVerified(user)) {
            throw new BusinessException("Account is already verified", "ALREADY_VERIFIED", 400);
        }

        otpService.verify(OtpService.Purpose.ACCOUNT_VERIFICATION, user.getEmail(), otpCode);

        user.setEmailVerified(true);
        user.setPhoneVerified(true);
        user = userRepository.save(user);
        log.info("Existing account verified: email={}", user.getEmail());
        return generateAuthResponse(user);
    }

    // ---------------------------------------------------------------- helpers

    private void authenticate(String identifier, String password) {
        authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(identifier, password)
        );
    }

    private User resolveUser(String identifier) {
        return userRepository.findByLoginIdentifier(identifier)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }

    private void requireUniqueContacts(String email, String mobileNumber) {
        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw new DuplicateResourceException("Email already registered: " + email);
        }
        if (userRepository.existsByMobileNumber(mobileNumber)) {
            throw new DuplicateResourceException("Mobile number already registered: " + mobileNumber);
        }
    }

    /**
     * A retry inside the OTP cooldown should still tell the caller to verify,
     * not fail with a rate-limit error that hides the real state.
     */
    private void sendAccountOtpIgnoringCooldown(User user) {
        try {
            otpService.generateAndSend(OtpService.Purpose.ACCOUNT_VERIFICATION,
                    user.getEmail(), user.getMobileNumber());
        } catch (BusinessException ex) {
            if (!"OTP_RATE_LIMIT".equals(ex.getErrorCode())) {
                throw ex;
            }
        }
    }

    private static boolean isVerified(User user) {
        return Boolean.TRUE.equals(user.getEmailVerified()) && Boolean.TRUE.equals(user.getPhoneVerified());
    }

    private PendingRegistration findPending(String email) {
        PendingRegistration pending = pendingRegistrations.get(pendingKey(email));
        if (pending == null
                || pending.createdAt().plusMinutes(PENDING_REGISTRATION_MINUTES).isBefore(LocalDateTime.now())) {
            pendingRegistrations.remove(pendingKey(email));
            throw new BusinessException(
                    "No pending sign-up found for this email, or it has expired. Please register again.",
                    "REGISTRATION_NOT_FOUND", 400);
        }
        return pending;
    }

    private void purgeStalePendingRegistrations() {
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(PENDING_REGISTRATION_MINUTES);
        pendingRegistrations.values().removeIf(p -> p.createdAt().isBefore(cutoff));
    }

    private static String pendingKey(String email) {
        return email.toLowerCase();
    }

    private AuthResponse generateAuthResponse(User user) {
        UserPrincipal principal = UserPrincipal.create(user);
        String token = jwtUtil.generateToken(principal);
        return new AuthResponse(
                user.getId(),
                token,
                "Bearer",
                user.getEmail(),
                user.getRole().name(),
                user.getFullName(),
                user.getMobileNumber(),
                user.getActive(),
                Boolean.TRUE.equals(user.getEmailVerified()),
                Boolean.TRUE.equals(user.getPhoneVerified()),
                System.currentTimeMillis() + jwtUtil.getExpirationMs()
        );
    }
}
