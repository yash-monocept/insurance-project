package com.insurance.insurancemgmt.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.insurance.insurancemgmt.support.IntegrationTestSupport;
import org.junit.jupiter.api.Test;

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

    @Test
    void customerCanRegisterAndRoleIsAlwaysCustomer() throws Exception {
        String email = unique("reg") + "@example.com";
        JsonNode node = body(send(post("/api/auth/register"), null, Map.of(
                "fullName", "Mallory",
                "email", email,
                "password", "Secret@123",
                "mobileNumber", "9876543210",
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
                "fullName", "Pending", "email", email, "password", "Secret@123", "mobileNumber", "9876543210"))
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
    void existingUnverifiedAccountCanLoginAndVerifyAfterwards() throws Exception {
        // Admin-created accounts start unverified, like accounts that predate verification.
        String email = unique("legacy") + "@insurance.com";
        send(post("/api/admin/users/agents"), adminToken(), Map.of(
                "fullName", "Legacy Agent", "email", email, "password", "Agent@1234", "mobileNumber", "9876500001"))
                .andExpect(status().isCreated());

        JsonNode login = body(send(post("/api/auth/login"), null, Map.of("email", email, "password", "Agent@1234"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token", notNullValue()))
                .andExpect(jsonPath("$.data.emailVerified").value(false))
                .andExpect(jsonPath("$.data.phoneVerified").value(false)));
        String token = login.at("/data/token").asText();

        send(post("/api/auth/verification/send-otp"), token, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").value(email));

        send(post("/api/auth/verification/verify-otp"), token, Map.of("otpCode", TEST_OTP))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emailVerified").value(true))
                .andExpect(jsonPath("$.data.phoneVerified").value(true));

        send(post("/api/auth/login"), null, Map.of("email", email, "password", "Agent@1234"))
                .andExpect(jsonPath("$.data.emailVerified").value(true));

        send(post("/api/auth/verification/send-otp"), token, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorType").value("ALREADY_VERIFIED"));
    }

    @Test
    void accountVerificationRequiresSignIn() throws Exception {
        send(post("/api/auth/verification/send-otp"), null, null).andExpect(status().isUnauthorized());
        send(post("/api/auth/verification/verify-otp"), null, Map.of("otpCode", TEST_OTP))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void duplicateEmailIsRejectedWith409() throws Exception {
        String email = registerCustomer();
        send(post("/api/auth/register"), null, Map.of(
                "fullName", "Again", "email", email, "password", "Secret@123", "mobileNumber", "9876543210"))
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
    void adminCanCreateAgentWhoCanThenLogin() throws Exception {
        String email = unique("agent") + "@insurance.com";
        send(post("/api/admin/users/agents"), adminToken(), Map.of(
                "fullName", "New Agent", "email", email, "password", "Agent@1234", "mobileNumber", "9876500000"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.role").value("AGENT"))
                .andExpect(jsonPath("$.data.password").doesNotExist());

        send(post("/api/auth/login"), null, Map.of("email", email, "password", "Agent@1234"))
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
