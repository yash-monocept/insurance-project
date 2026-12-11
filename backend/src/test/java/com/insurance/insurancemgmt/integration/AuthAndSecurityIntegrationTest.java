package com.insurance.insurancemgmt.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.insurance.insurancemgmt.security.JwtUtil;
import com.insurance.insurancemgmt.security.UserPrincipal;
import com.insurance.insurancemgmt.support.IntegrationTestSupport;
import com.insurance.insurancemgmt.user.User;
import com.insurance.insurancemgmt.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Authentication, JWT and role-based access: AC-001..006, FR-AUTH-*, SEC-AUTH-*,
 * SEC-AUTHZ-*, EXC-002/005/006/007/008/012/013, SRS 18.2 error structure.
 */
class AuthAndSecurityIntegrationTest extends IntegrationTestSupport {

    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;

    @Test
    void customerCanRegisterAndRoleIsAlwaysCustomer() throws Exception {
        String email = unique("reg") + "@example.com";
        JsonNode node = body(send(post("/api/auth/register"), null, Map.of(
                "fullName", "Mallory",
                "email", email,
                "password", "Secret@123",
                "mobileNumber", uniqueMobile(),
                "role", "ADMIN"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.token").doesNotExist())
                .andExpect(jsonPath("$.timestamp", notNullValue())));
        assertThat(node.toString()).doesNotContain("Secret@123").doesNotContainIgnoringCase("\"password\"");

        JsonNode verified = body(send(post("/api/auth/register/verify"), null, Map.of("email", email, "otpCode", TEST_OTP))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.token", notNullValue()))
                .andExpect(jsonPath("$.data.emailVerified").value(true))
                .andExpect(jsonPath("$.data.phoneVerified").value(true)));

        assertThat(verified.at("/data/role").asText()).isEqualTo("CUSTOMER");
        assertThat(verified.toString()).doesNotContain("Secret@123").doesNotContainIgnoringCase("\"password\"");
    }

    @Test
    void signUpIsNotCreatedUntilOtpIsVerified() throws Exception {
        String email = unique("pending") + "@example.com";
        send(post("/api/auth/register"), null, Map.of(
                "fullName", "Pending", "email", email, "password", "Secret@123", "mobileNumber", uniqueMobile()))
                .andExpect(status().isAccepted());

        // No account exists yet, so login fails like any unknown email.
        send(post("/api/auth/login"), null, Map.of("email", email, "password", "Secret@123"))
                .andExpect(status().isUnauthorized());

        send(post("/api/auth/register/verify"), null, Map.of("email", email, "otpCode", "000000"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorType").value("INVALID_OTP"));

        send(post("/api/auth/register/verify"), null, Map.of("email", email, "otpCode", TEST_OTP))
                .andExpect(status().isCreated());

        send(post("/api/auth/login"), null, Map.of("email", email, "password", "Secret@123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emailVerified").value(true));
    }

    @Test
    void verifyingUnknownSignUpIsRejected() throws Exception {
        send(post("/api/auth/register/verify"), null, Map.of("email", unique("ghost") + "@example.com", "otpCode", TEST_OTP))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorType").value("REGISTRATION_NOT_FOUND"));
    }

    @Test
    void unverifiedAccountCannotLoginAndMustVerifyFirst() throws Exception {
        // Admin-created accounts start unverified, like accounts that predate verification.
        String email = unique("legacy") + "@insurance.com";
        String mobile = uniqueMobile();
        send(post("/api/admin/users/agents"), adminToken(), Map.of(
                "fullName", "Legacy Agent", "email", email, "password", "Agent@1234", "mobileNumber", mobile))
                .andExpect(status().isCreated());

        // Correct credentials, but no session until both contacts are verified.
        send(post("/api/auth/login"), null, Map.of("identifier", email, "password", "Agent@1234"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorType").value("ACCOUNT_NOT_VERIFIED"))
                .andExpect(jsonPath("$.data").doesNotExist());

        // The login attempt already sent the OTP; verifying returns the session.
        send(post("/api/auth/verification/verify-otp"), null, Map.of(
                "identifier", email, "password", "Agent@1234", "otpCode", TEST_OTP))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token", notNullValue()))
                .andExpect(jsonPath("$.data.emailVerified").value(true))
                .andExpect(jsonPath("$.data.phoneVerified").value(true));

        send(post("/api/auth/login"), null, Map.of("identifier", email, "password", "Agent@1234"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emailVerified").value(true));

        send(post("/api/auth/verification/send-otp"), null, Map.of(
                "identifier", email, "password", "Agent@1234"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorType").value("ALREADY_VERIFIED"));
    }

    @Test
    void accountVerificationRechecksThePassword() throws Exception {
        String email = unique("legacy") + "@insurance.com";
        send(post("/api/admin/users/agents"), adminToken(), Map.of(
                "fullName", "Legacy Agent", "email", email, "password", "Agent@1234",
                "mobileNumber", uniqueMobile()))
                .andExpect(status().isCreated());

        send(post("/api/auth/verification/send-otp"), null, Map.of(
                "identifier", email, "password", "wrong-password"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorType").value("INVALID_CREDENTIALS"));

        send(post("/api/auth/verification/verify-otp"), null, Map.of(
                "identifier", email, "password", "wrong-password", "otpCode", TEST_OTP))
                .andExpect(status().isUnauthorized());

        send(post("/api/auth/verification/send-otp"), null, Map.of(
                "identifier", "ghost-" + email, "password", "Agent@1234"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void staleTokenFromAnUnverifiedAccountIsRejected() throws Exception {
        String email = unique("legacy") + "@insurance.com";
        send(post("/api/admin/users/agents"), adminToken(), Map.of(
                "fullName", "Legacy Agent", "email", email, "password", "Agent@1234",
                "mobileNumber", uniqueMobile()))
                .andExpect(status().isCreated());

        User user = userRepository.findByEmail(email).orElseThrow();
        String token = jwtUtil.generateToken(UserPrincipal.create(user));

        send(get("/api/customers/me"), token, null)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value(
                        "Account verification required. Sign in and verify your email address."));
    }

    @Test
    void customerCanLoginWithMobileNumberInsteadOfEmail() throws Exception {
        String email = unique("phone") + "@example.com";
        String mobile = uniqueMobile();
        send(post("/api/auth/register"), null, Map.of(
                "fullName", "Phone Login", "email", email, "password", CUSTOMER_PASSWORD,
                "mobileNumber", mobile))
                .andExpect(status().isAccepted());
        send(post("/api/auth/register/verify"), null, Map.of("email", email, "otpCode", TEST_OTP))
                .andExpect(status().isCreated());

        send(post("/api/auth/login"), null, Map.of("identifier", mobile, "password", CUSTOMER_PASSWORD))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token", notNullValue()))
                .andExpect(jsonPath("$.data.email").value(email))
                .andExpect(jsonPath("$.data.mobileNumber").value(mobile));
    }

    @Test
    void mobileNumberMustBeUnique() throws Exception {
        String mobile = uniqueMobile();
        String firstEmail = unique("first") + "@example.com";
        send(post("/api/auth/register"), null, Map.of(
                "fullName", "First", "email", firstEmail, "password", CUSTOMER_PASSWORD,
                "mobileNumber", mobile))
                .andExpect(status().isAccepted());
        send(post("/api/auth/register/verify"), null, Map.of("email", firstEmail, "otpCode", TEST_OTP))
                .andExpect(status().isCreated());

        send(post("/api/auth/register"), null, Map.of(
                "fullName", "Second", "email", unique("second") + "@example.com",
                "password", CUSTOMER_PASSWORD, "mobileNumber", mobile))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorType").value("DUPLICATE_RESOURCE"));
    }

    @Test
    void duplicateEmailIsRejectedWith409() throws Exception {
        String email = registerCustomer();
        send(post("/api/auth/register"), null, Map.of(
                "fullName", "Again", "email", email, "password", "Secret@123", "mobileNumber", uniqueMobile()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorType").value("DUPLICATE_RESOURCE"));
    }

    @Test
    void duplicateEmailIsRejectedCaseInsensitively() throws Exception {
        String email = registerCustomer();
        send(post("/api/auth/register"), null, Map.of(
                "fullName", "Again", "email", email.toUpperCase(java.util.Locale.ROOT),
                "password", "Secret@123", "mobileNumber", uniqueMobile()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorType").value("DUPLICATE_RESOURCE"));
    }

    @Test
    void registrationValidationFailuresReturnStructured400() throws Exception {
        send(post("/api/auth/register"), null, Map.of(
                "fullName", "", "email", "not-an-email", "password", "short", "mobileNumber", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.timestamp", notNullValue()))
                .andExpect(jsonPath("$.statusCode").value(400))
                .andExpect(jsonPath("$.errorType").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.message", notNullValue()))
                .andExpect(jsonPath("$.path").value("/api/auth/register"));
    }

    @Test
    void loginReturnsBearerTokenWithExpiry() throws Exception {
        send(post("/api/auth/login"), null, Map.of("email", ADMIN_EMAIL, "password", ADMIN_PASSWORD))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token", notNullValue()))
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.data.email").value(ADMIN_EMAIL))
                .andExpect(jsonPath("$.data.role").value("ADMIN"))
                .andExpect(jsonPath("$.data.expiryTime", notNullValue()));
    }

    @Test
    void wrongPasswordReturns401() throws Exception {
        send(post("/api/auth/login"), null, Map.of("email", ADMIN_EMAIL, "password", "wrong-password"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorType").value("INVALID_CREDENTIALS"));
    }

    @Test
    void unknownEmailReturns401NotLeakingExistence() throws Exception {
        send(post("/api/auth/login"), null, Map.of("email", "nobody@example.com", "password", "whatever1"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorType").value("INVALID_CREDENTIALS"));
    }

    @Test
    void deactivatedUserCannotLoginAndExistingTokenStopsWorking() throws Exception {
        String email = registerCustomer();
        String customerToken = login(email, CUSTOMER_PASSWORD);
        String admin = adminToken();

        JsonNode users = body(send(get("/api/admin/users?keyword=" + email), admin, null).andExpect(status().isOk()));
        long userId = users.at("/data/records/0/id").asLong();

        send(patch("/api/admin/users/" + userId + "/status"), admin, Map.of("active", "false", "reason", "test"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.active").value(false));

        send(post("/api/auth/login"), null, Map.of("email", email, "password", CUSTOMER_PASSWORD))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorType").value("INACTIVE_USER"));

        send(get("/api/customers/me"), customerToken, null).andExpect(status().isUnauthorized());
    }

    @Test
    void protectedEndpointWithoutTokenReturnsStructured401() throws Exception {
        send(get("/api/policies"), null, null)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.statusCode").value(401))
                .andExpect(jsonPath("$.errorType").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.path").value("/api/policies"));
    }

    @Test
    void malformedTokenReturns401() throws Exception {
        send(get("/api/policies"), "not.a.jwt", null)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Invalid JWT token."));
    }

    @Test
    void customerCannotReachAdminOrAgentEndpoints() throws Exception {
        String customer = customerWithProfile();
        send(get("/api/admin/users"), customer, null).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorType").value("ACCESS_DENIED"));
        send(get("/api/policies"), customer, null).andExpect(status().isForbidden());
        send(get("/api/claims"), customer, null).andExpect(status().isForbidden());
        send(get("/api/payments"), customer, null).andExpect(status().isForbidden());
        send(get("/api/customers"), customer, null).andExpect(status().isForbidden());
    }

    @Test
    void agentCannotManageProductsPlansOrUsers() throws Exception {
        String agent = agentToken();
        send(post("/api/admin/products"), agent, Map.of(
                "productName", "X", "productType", "HEALTH", "description", "d", "active", true))
                .andExpect(status().isForbidden());
        send(post("/api/plans"), agent, Map.of(
                "productId", 1, "planName", "P", "coverageAmount", "10000", "premiumAmount", "100",
                "premiumType", "ANNUAL", "durationYears", 1, "termsAndConditions", "t"))
                .andExpect(status().isForbidden());
        send(get("/api/admin/users"), agent, null).andExpect(status().isForbidden());
        send(post("/api/admin/users/agents"), agent, Map.of()).andExpect(status().isForbidden());
    }

    @Test
    void adminAndAgentCannotUseCustomerOnlyEndpoints() throws Exception {
        for (String token : new String[]{adminToken(), agentToken()}) {
            send(post("/api/policies/purchase"), token, Map.of("planId", 1, "startDate", "2030-01-01"))
                    .andExpect(status().isForbidden());
            send(post("/api/claims"), token, claimPayload(1, "10")).andExpect(status().isForbidden());
            send(get("/api/claims/me"), token, null).andExpect(status().isForbidden());
        }
    }

    @Test
    void adminCanCreateAgentWhoCanThenLoginAfterVerification() throws Exception {
        String email = unique("agent") + "@insurance.com";
        send(post("/api/admin/users/agents"), adminToken(), Map.of(
                "fullName", "New Agent", "email", email, "password", "Agent@1234",
                "mobileNumber", uniqueMobile()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.role").value("AGENT"))
                .andExpect(jsonPath("$.data.password").doesNotExist());

        // A brand-new agent must verify both contacts first.
        send(post("/api/auth/login"), null, Map.of("identifier", email, "password", "Agent@1234"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorType").value("ACCOUNT_NOT_VERIFIED"));

        send(post("/api/auth/verification/verify-otp"), null, Map.of(
                "identifier", email, "password", "Agent@1234", "otpCode", TEST_OTP))
                .andExpect(status().isOk());

        send(post("/api/auth/login"), null, Map.of("identifier", email, "password", "Agent@1234"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("AGENT"));
    }

    @Test
    void userListingNeverExposesPasswords() throws Exception {
        JsonNode node = body(send(get("/api/admin/users?size=100"), adminToken(), null).andExpect(status().isOk()));
        assertThat(node.toString()).doesNotContainIgnoringCase("password").doesNotContain("$2a$");
    }

    @Test
    void unknownResourceReturns404() throws Exception {
        send(get("/api/policies/999999"), adminToken(), null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorType").value("RESOURCE_NOT_FOUND"));
    }
}
