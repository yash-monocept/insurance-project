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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end business flows: AC-009..AC-021, policy lifecycle (SRS 14),
 * payment rules (SRS 16), claim lifecycle (SRS 15), EXC-004/009/010/011/015/016.
 */
class PolicyClaimLifecycleIntegrationTest extends IntegrationTestSupport {

    @Test
    void fullHappyPathFromPurchaseToApprovedClaim() throws Exception {
        long planId = activePlan();
        String customer = customerWithProfile();

        long policyId = purchase(customer, planId);
        send(get("/api/policies/" + policyId), customer, null)
                .andExpect(jsonPath("$.data.policyStatus").value("PENDING_PAYMENT"));

        pay(customer, policyId, "5000", "SUCCESS")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.paymentStatus").value("SUCCESS"));
        send(get("/api/policies/" + policyId), customer, null)
                .andExpect(jsonPath("$.data.policyStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.data.totalPremiumPaid").value(5000.0));

        long claimId = submitClaim(customer, policyId);
        String agent = agentToken();
        String admin = adminToken();

        review(agent, claimId).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.claimStatus").value("UNDER_REVIEW"));
        recommend(agent, claimId, "RECOMMENDED_FOR_APPROVAL").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.agentRemarks").value("Agent recommendation"));
        decide(admin, claimId, "APPROVED").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.claimStatus").value("APPROVED"))
                .andExpect(jsonPath("$.data.adminRemarks").value("Final decision"));

        JsonNode history = body(send(get("/api/claims/" + claimId + "/history?sortDir=asc"), admin, null)
                .andExpect(status().isOk()));
        assertThat(history.at("/data/totalRecords").asInt()).isEqualTo(4);
        assertThat(history.at("/data/records/0/newStatus").asText()).isEqualTo("SUBMITTED");
        assertThat(history.at("/data/records/3/newStatus").asText()).isEqualTo("APPROVED");
        assertThat(history.at("/data/records/3/previousStatus").asText()).isEqualTo("RECOMMENDED_FOR_APPROVAL");
        assertThat(history.at("/data/records/3/updatedBy").asText()).isEqualTo(ADMIN_EMAIL);
        assertThat(history.at("/data/records/1/updatedBy").asText()).isEqualTo(AGENT_EMAIL);

        // CLM-BR-009 / EXC-016: terminal claims cannot change again.
        decide(admin, claimId, "REJECTED").andExpect(status().isBadRequest());
        review(agent, claimId).andExpect(status().isBadRequest());
    }

    @Test
    void purchaseRequiresCompletedProfile() throws Exception {
        long planId = activePlan();
        String freshCustomer = login(registerCustomer(), CUSTOMER_PASSWORD);

        send(post("/api/policies/purchase"), freshCustomer,
                Map.of("planId", planId, "startDate", LocalDate.now().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorType").value("PROFILE_INCOMPLETE"));
    }

    @Test
    void failedAndPendingPaymentsDoNotActivatePolicy() throws Exception {
        long planId = activePlan();
        String customer = customerWithProfile();
        long policyId = purchase(customer, planId);

        pay(customer, policyId, "5000", "FAILED").andExpect(status().isCreated());
        pay(customer, policyId, "5000", "PENDING").andExpect(status().isCreated());

        send(get("/api/policies/" + policyId), customer, null)
                .andExpect(jsonPath("$.data.policyStatus").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.data.totalPremiumPaid").value(0.0));

        send(get("/api/payments/me"), customer, null)
                .andExpect(jsonPath("$.data.totalRecords").value(2));
    }

    @Test
    void duplicateTransactionReferenceIsRejected() throws Exception {
        long planId = activePlan();
        String customer = customerWithProfile();
        long policyId = purchase(customer, planId);
        Map<String, Object> payment = Map.of("policyId", policyId, "amount", "100", "paymentMode", "CARD",
                "transactionReference", unique("DUP"), "paymentStatus", "FAILED");

        send(post("/api/payments"), customer, payment).andExpect(status().isCreated());
        send(post("/api/payments"), customer, payment)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorType").value("DUPLICATE_RESOURCE"));
    }

    @Test
    void zeroOrNegativePaymentAmountIsRejected() throws Exception {
        long planId = activePlan();
        String customer = customerWithProfile();
        long policyId = purchase(customer, planId);

        pay(customer, policyId, "0", "SUCCESS").andExpect(status().isBadRequest());
        pay(customer, policyId, "-10", "SUCCESS").andExpect(status().isBadRequest());
    }

    @Test
    void agentCanIssuePolicyAndRecordPaymentOnBehalfOfCustomer() throws Exception {
        long planId = activePlan();
        String customer = customerWithProfile();
        long customerId = body(send(get("/api/customers/me"), customer, null)).at("/data/id").asLong();
        String agent = agentToken();

        JsonNode issued = body(send(post("/api/policies/issue"), agent, Map.of(
                "customerId", customerId, "planId", planId, "startDate", LocalDate.now().toString()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.policyStatus").value("PENDING_PAYMENT")));
        long policyId = issued.at("/data/id").asLong();

        pay(agent, policyId, "5000", "SUCCESS").andExpect(status().isCreated());
        send(get("/api/policies/me"), customer, null)
                .andExpect(jsonPath("$.data.records[0].policyStatus").value("ACTIVE"));
    }

    @Test
    void cancelledPolicyRejectsPaymentsAndClaims() throws Exception {
        long planId = activePlan();
        String customer = customerWithProfile();
        long policyId = activePolicy(customer, planId);

        send(patch("/api/policies/" + policyId + "/cancel"), agentToken(), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.policyStatus").value("CANCELLED"));

        pay(customer, policyId, "5000", "SUCCESS").andExpect(status().isBadRequest());
        send(post("/api/claims"), customer, claimPayload(policyId, "100")).andExpect(status().isBadRequest());
        send(patch("/api/policies/" + policyId + "/cancel"), adminToken(), null).andExpect(status().isBadRequest());
    }

    @Test
    void claimRules() throws Exception {
        long planId = activePlan();
        String customer = customerWithProfile();

        long pendingPolicy = purchase(customer, planId);
        send(post("/api/claims"), customer, claimPayload(pendingPolicy, "100"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorType").value("INVALID_POLICY_STATUS"));

        long activePolicyId = activePolicy(customer, planId);
        send(post("/api/claims"), customer, claimPayload(activePolicyId, "100000.01"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorType").value("CLAIM_AMOUNT_EXCEEDS_COVERAGE"));

        Map<String, Object> future = new java.util.HashMap<>(claimPayload(activePolicyId, "100"));
        future.put("incidentDate", LocalDate.now().plusDays(1).toString());
        send(post("/api/claims"), customer, future).andExpect(status().isBadRequest());

        Map<String, Object> noDocument = new java.util.HashMap<>(claimPayload(activePolicyId, "100"));
        noDocument.remove("documentReference");
        send(post("/api/claims"), customer, noDocument).andExpect(status().isBadRequest());
    }

    @Test
    void agentCannotFinallyDecideAndAdminCannotReview() throws Exception {
        long planId = activePlan();
        String customer = customerWithProfile();
        long claimId = submitClaim(customer, activePolicy(customer, planId));
        String agent = agentToken();

        review(adminToken(), claimId).andExpect(status().isForbidden());
        review(agent, claimId).andExpect(status().isOk());
        recommend(agent, claimId, "RECOMMENDED_FOR_REJECTION").andExpect(status().isOk());
        decide(agent, claimId, "REJECTED").andExpect(status().isForbidden());
        decide(adminToken(), claimId, "REJECTED").andExpect(status().isOk());
    }

    @Test
    void customerCannotAccessAnotherCustomersData() throws Exception {
        long planId = activePlan();
        String owner = customerWithProfile();
        String intruder = customerWithProfile();
        long policyId = activePolicy(owner, planId);
        long claimId = submitClaim(owner, policyId);

        send(get("/api/policies/" + policyId), intruder, null).andExpect(status().isForbidden());
        send(get("/api/claims/" + claimId), intruder, null).andExpect(status().isForbidden());
        send(get("/api/claims/" + claimId + "/history"), intruder, null).andExpect(status().isForbidden());
        pay(intruder, policyId, "10", "SUCCESS").andExpect(status().isForbidden());
        send(post("/api/claims"), intruder, claimPayload(policyId, "10")).andExpect(status().isForbidden());

        send(get("/api/policies/me"), intruder, null).andExpect(jsonPath("$.data.totalRecords").value(0));
        send(get("/api/claims/me"), intruder, null).andExpect(jsonPath("$.data.totalRecords").value(0));
        send(get("/api/payments/me"), intruder, null).andExpect(jsonPath("$.data.totalRecords").value(0));
    }

    @Test
    void customerProfileUpdateAndValidation() throws Exception {
        String customer = customerWithProfile();
        send(get("/api/customers/me"), customer, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.city").value("Pune"))
                .andExpect(jsonPath("$.data.email").exists());

        Map<String, Object> futureDob = new java.util.HashMap<>(profilePayload());
        futureDob.put("dateOfBirth", LocalDate.now().plusDays(1).toString());
        send(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/customers/me"),
                customer, futureDob).andExpect(status().isBadRequest());
    }
}
