package com.insurance.insurancemgmt.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.insurance.insurancemgmt.support.IntegrationTestSupport;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Regression tests for gaps found while auditing the code against the SRS.
 * Each test asserts the behaviour the SRS requires; they fail until the
 * corresponding defect is fixed.
 */
class SrsDefectRegressionIntegrationTest extends IntegrationTestSupport {

    /** FR-CUS-001 / AC-009: registration pre-creates an empty profile, so POST /profile returns 409. */
    @Test
    void newlyRegisteredCustomerCanCreateProfile() throws Exception {
        String customer = login(registerCustomer(), CUSTOMER_PASSWORD);
        send(post("/api/customers/profile"), customer, profilePayload()).andExpect(status().isCreated());
    }

    /** SEC-AUTHZ-005 / EXC-015: GET /api/claims/{id}/documents has no ownership check. */
    @Test
    void customerCannotReadAnotherCustomersClaimDocuments() throws Exception {
        long planId = activePlan();
        String owner = customerWithProfile();
        long claimId = submitClaim(owner, activePolicy(owner, planId));

        send(get("/api/claims/" + claimId + "/documents"), customerWithProfile(), null)
                .andExpect(status().isForbidden());
    }

    /** FR-USER-007 / SRS 26.5: the "active" filter is ignored unless "role" is also supplied. */
    @Test
    void userListingFiltersByActiveStatusAlone() throws Exception {
        String admin = adminToken();
        String email = registerCustomer();
        long userId = body(send(get("/api/admin/users?keyword=" + email), admin, null))
                .at("/data/records/0/id").asLong();
        send(patch("/api/admin/users/" + userId + "/status"), admin, Map.of("active", "false"))
                .andExpect(status().isOk());

        JsonNode node = body(send(get("/api/admin/users?active=true&size=100"), admin, null)
                .andExpect(status().isOk()));
        node.at("/data/records").forEach(u -> assertThat(u.get("active").asBoolean()).isTrue());
    }

    /** SRS 17.5 "Start Date: Required": a missing startDate causes an NPE and a 500. */
    @Test
    void purchaseWithoutStartDateIsValidationError() throws Exception {
        send(post("/api/policies/purchase"), customerWithProfile(), Map.of("planId", activePlan()))
                .andExpect(status().isBadRequest());
    }

    /** PRD-BR-002: plans under a deactivated product remain purchasable. */
    @Test
    void planUnderDeactivatedProductCannotBePurchased() throws Exception {
        String admin = adminToken();
        long productId = createProduct(admin, true);
        long planId = createPlan(admin, productId, "100000", "5000");
        send(patch("/api/admin/products/" + productId + "/status?active=false"), admin, null)
                .andExpect(status().isOk());

        send(post("/api/policies/purchase"), customerWithProfile(),
                Map.of("planId", planId, "startDate", LocalDate.now().toString()))
                .andExpect(status().isBadRequest());
    }

    /**
     * SRS 18.3 / SEC-AUTHZ-007: a forbidden role must get 403. For /api/plans (and other
     * endpoints secured only by @PreAuthorize) body validation runs first, so an agent
     * sending an invalid body gets 400 and learns about the request schema.
     */
    @Test
    void forbiddenRoleGets403EvenWithInvalidBody() throws Exception {
        send(post("/api/plans"), agentToken(), Map.of()).andExpect(status().isForbidden());
        send(post("/api/policies/issue"), customerWithProfile(), Map.of()).andExpect(status().isForbidden());
    }

    /** CUS-BR-003: issuance by agent/admin skips the completed-profile check that purchase enforces. */
    @Test
    void policyCannotBeIssuedToCustomerWithIncompleteProfile() throws Exception {
        String customer = login(registerCustomer(), CUSTOMER_PASSWORD);
        long customerId = body(send(get("/api/customers/me"), customer, null)).at("/data/id").asLong();

        send(post("/api/policies/issue"), agentToken(), Map.of(
                "customerId", customerId, "planId", activePlan(), "startDate", LocalDate.now().toString()))
                .andExpect(status().isBadRequest());
    }
}
