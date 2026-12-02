package com.insurance.insurancemgmt.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import com.insurance.insurancemgmt.authentication.OtpGenerator;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Boots the full application against in-memory H2 and offers helpers for the
 * common API flows. The DatabaseSeeder runs on startup, so the demo admin and
 * agent accounts are available. Every helper uses unique names so test classes
 * can share one application context without colliding.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(IntegrationTestSupport.FixedOtpConfig.class)
public abstract class IntegrationTestSupport {

    /** Every OTP issued during tests is this code. */
    protected static final String TEST_OTP = "123456";

    @TestConfiguration
    static class FixedOtpConfig {
        @Bean
        @Primary
        OtpGenerator fixedOtpGenerator() {
            return () -> TEST_OTP;
        }
    }

    protected static final String ADMIN_EMAIL = "admin@insurance.com";
    protected static final String ADMIN_PASSWORD = "Admin@123";
    protected static final String AGENT_EMAIL = "agent1@insurance.com";
    protected static final String AGENT_PASSWORD = "Agent@123";
    protected static final String CUSTOMER_PASSWORD = "Secret@123";

    @Autowired protected MockMvc mockMvc;
    @Autowired protected ObjectMapper objectMapper;

    protected static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** A unique 10-digit number, so registration's mobile-number uniqueness holds across tests. */
    protected static String uniqueMobile() {
        long value = Math.abs(UUID.randomUUID().getLeastSignificantBits() % 1_000_000_000L);
        return "9" + String.format("%09d", value);
    }

    protected String json(Object body) throws Exception {
        return objectMapper.writeValueAsString(body);
    }

    protected JsonNode body(ResultActions actions) throws Exception {
        MvcResult result = actions.andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    protected MockHttpServletRequestBuilder withAuth(MockHttpServletRequestBuilder request, String token) {
        return request.header("Authorization", "Bearer " + token);
    }

    protected ResultActions send(MockHttpServletRequestBuilder request, String token, Object payload) throws Exception {
        MockHttpServletRequestBuilder builder = token == null ? request : withAuth(request, token);
        if (payload != null) {
            builder = builder.contentType(MediaType.APPLICATION_JSON).content(json(payload));
        }
        return mockMvc.perform(builder);
    }

    protected String login(String email, String password) throws Exception {
        JsonNode node = body(send(post("/api/auth/login"), null, Map.of("email", email, "password", password))
                .andExpect(status().isOk()));
        return node.at("/data/token").asText();
    }

    protected String adminToken() throws Exception {
        return login(ADMIN_EMAIL, ADMIN_PASSWORD);
    }

    protected String agentToken() throws Exception {
        return login(AGENT_EMAIL, AGENT_PASSWORD);
    }

    /** Registers a new customer (sign-up + OTP verification) and returns their email. */
    protected String registerCustomer() throws Exception {
        String email = unique("cust") + "@example.com";
        send(post("/api/auth/register"), null, Map.of(
                "fullName", "Test Customer",
                "email", email,
                "password", CUSTOMER_PASSWORD,
                "mobileNumber", uniqueMobile()))
                .andExpect(status().isAccepted());
        send(post("/api/auth/register/verify"), null, Map.of("email", email, "otpCode", TEST_OTP))
                .andExpect(status().isCreated());
        return email;
    }

    protected Map<String, Object> profilePayload() {
        return Map.of(
                "dateOfBirth", "1990-04-12",
                "address", "12 MG Road",
                "city", "Pune",
                "state", "MH",
                "pinCode", "411001",
                "nomineeName", "Asha",
                "nomineeRelation", "Spouse");
    }

    /** Registers a customer, completes their profile and returns their token. */
    protected String customerWithProfile() throws Exception {
        String token = login(registerCustomer(), CUSTOMER_PASSWORD);
        send(put("/api/customers/me"), token, profilePayload()).andExpect(status().isOk());
        return token;
    }

    protected long createProduct(String adminToken, boolean active) throws Exception {
        JsonNode node = body(send(post("/api/admin/products"), adminToken, Map.of(
                "productName", unique("Product"),
                "productType", "HEALTH",
                "description", "Test product",
                "active", active))
                .andExpect(status().isCreated()));
        return node.at("/data/id").asLong();
    }

    protected long createPlan(String adminToken, long productId, String coverage, String premium) throws Exception {
        JsonNode node = body(send(post("/api/plans"), adminToken, Map.of(
                "productId", productId,
                "planName", unique("Plan"),
                "coverageAmount", coverage,
                "premiumAmount", premium,
                "premiumType", "ANNUAL",
                "durationYears", 1,
                "termsAndConditions", "Standard terms",
                "active", true))
                .andExpect(status().isCreated()));
        return node.at("/data/id").asLong();
    }

    /** Creates an active product with one active plan (coverage 100000, premium 5000). */
    protected long activePlan() throws Exception {
        String admin = adminToken();
        return createPlan(admin, createProduct(admin, true), "100000", "5000");
    }

    protected long purchase(String customerToken, long planId) throws Exception {
        JsonNode node = body(send(post("/api/policies/purchase"), customerToken, Map.of(
                "planId", planId,
                "startDate", LocalDate.now().toString()))
                .andExpect(status().isCreated()));
        return node.at("/data/id").asLong();
    }

    protected ResultActions pay(String token, long policyId, String amount, String paymentStatus) throws Exception {
        return send(post("/api/payments"), token, Map.of(
                "policyId", policyId,
                "amount", amount,
                "paymentMode", "UPI",
                "transactionReference", unique("TXN"),
                "paymentStatus", paymentStatus));
    }

    /** Purchases and fully pays a policy, returning the ACTIVE policy id. */
    protected long activePolicy(String customerToken, long planId) throws Exception {
        long policyId = purchase(customerToken, planId);
        pay(customerToken, policyId, "5000", "SUCCESS").andExpect(status().isCreated());
        return policyId;
    }

    protected Map<String, Object> claimPayload(long policyId, String amount) {
        return Map.of(
                "policyId", policyId,
                "claimAmount", amount,
                "claimReason", "Hospitalisation",
                "incidentDate", LocalDate.now().toString(),
                "documentName", "Discharge summary",
                "documentType", "MEDICAL",
                "documentReference", "discharge.pdf");
    }

    protected long submitClaim(String customerToken, long policyId) throws Exception {
        JsonNode node = body(send(post("/api/claims"), customerToken, claimPayload(policyId, "2500"))
                .andExpect(status().isCreated()));
        return node.at("/data/id").asLong();
    }

    protected ResultActions review(String token, long claimId) throws Exception {
        return send(patch("/api/claims/" + claimId + "/review"), token,
                Map.of("recommendedStatus", "UNDER_REVIEW", "remarks", "Taking for review"));
    }

    protected ResultActions recommend(String token, long claimId, String status) throws Exception {
        return send(patch("/api/claims/" + claimId + "/recommendation"), token,
                Map.of("recommendedStatus", status, "remarks", "Agent recommendation"));
    }

    protected ResultActions decide(String token, long claimId, String status) throws Exception {
        return send(patch("/api/claims/" + claimId + "/decision"), token,
                Map.of("finalStatus", status, "remarks", "Final decision"));
    }
}
