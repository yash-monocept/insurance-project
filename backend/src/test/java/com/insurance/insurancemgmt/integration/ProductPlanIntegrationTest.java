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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Product and plan management: AC-007, AC-008, PRD-BR-*, PLN-BR-*, FR-PLN-*, EXC-003.
 */
class ProductPlanIntegrationTest extends IntegrationTestSupport {

    @Test
    void duplicateProductNameIsRejectedOnCreateAndUpdate() throws Exception {
        String admin = adminToken();
        String name = unique("Dup");
        Map<String, Object> product = Map.of("productName", name, "productType", "MOTOR",
                "description", "d", "active", true);
        send(post("/api/admin/products"), admin, product).andExpect(status().isCreated());
        send(post("/api/admin/products"), admin, product)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorType").value("DUPLICATE_RESOURCE"));

        long other = createProduct(admin, true);
        send(put("/api/admin/products/" + other), admin, product).andExpect(status().isConflict());
    }

    @Test
    void invalidProductTypeIsRejected() throws Exception {
        send(post("/api/admin/products"), adminToken(), Map.of(
                "productName", unique("P"), "productType", "PET", "description", "d", "active", true))
                .andExpect(status().isBadRequest());
    }

    @Test
    void productCanBeUpdatedAndDeactivated() throws Exception {
        String admin = adminToken();
        long id = createProduct(admin, true);
        String newName = unique("Renamed");

        send(put("/api/admin/products/" + id), admin, Map.of(
                "productName", newName, "productType", "LIFE", "description", "updated", "active", true))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.productName").value(newName))
                .andExpect(jsonPath("$.data.productType").value("LIFE"));

        send(patch("/api/admin/products/" + id + "/status?active=false"), admin, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.active").value(false));
    }

    @Test
    void customerCatalogueShowsOnlyActiveProducts() throws Exception {
        String admin = adminToken();
        long inactive = createProduct(admin, false);
        JsonNode node = body(send(get("/api/products?size=100"), customerWithProfile(), null)
                .andExpect(status().isOk()));
        node.at("/data/records").forEach(p -> {
            assertThat(p.get("active").asBoolean()).isTrue();
            assertThat(p.get("id").asLong()).isNotEqualTo(inactive);
        });
    }

    @Test
    void planRequiresCoverageGreaterThanPremium() throws Exception {
        String admin = adminToken();
        long productId = createProduct(admin, true);
        send(post("/api/plans"), admin, Map.of(
                "productId", productId, "planName", "Bad", "coverageAmount", "5000", "premiumAmount", "5000",
                "premiumType", "ANNUAL", "durationYears", 1, "termsAndConditions", "t"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorType").value("INVALID_PLAN"));
    }

    @Test
    void planFieldValidation() throws Exception {
        String admin = adminToken();
        long productId = createProduct(admin, true);
        send(post("/api/plans"), admin, Map.of(
                "productId", productId, "planName", "", "coverageAmount", "0", "premiumAmount", "-1",
                "premiumType", "ANNUAL", "durationYears", 0, "termsAndConditions", ""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorType").value("VALIDATION_ERROR"));
    }

    @Test
    void planCannotBeCreatedUnderInactiveProduct() throws Exception {
        String admin = adminToken();
        long productId = createProduct(admin, false);
        send(post("/api/plans"), admin, Map.of(
                "productId", productId, "planName", "P", "coverageAmount", "10000", "premiumAmount", "100",
                "premiumType", "ONE_TIME", "durationYears", 1, "termsAndConditions", "t"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorType").value("INACTIVE_PRODUCT"));
    }

    @Test
    void deactivatedPlanCannotBePurchasedOrIssued() throws Exception {
        String admin = adminToken();
        long planId = createPlan(admin, createProduct(admin, true), "100000", "5000");
        send(patch("/api/plans/" + planId + "/status?active=false"), admin, null).andExpect(status().isOk());

        send(post("/api/policies/purchase"), customerWithProfile(),
                Map.of("planId", planId, "startDate", LocalDate.now().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorType").value("INACTIVE_PLAN"));
    }

    @Test
    void customerSeesOnlyActivePlansAndCanFilterByProduct() throws Exception {
        String admin = adminToken();
        long productId = createProduct(admin, true);
        long active = createPlan(admin, productId, "100000", "5000");
        long inactive = createPlan(admin, productId, "100000", "5000");
        send(patch("/api/plans/" + inactive + "/status?active=false"), admin, null).andExpect(status().isOk());

        JsonNode node = body(send(get("/api/plans?productId=" + productId), customerWithProfile(), null)
                .andExpect(status().isOk()));
        assertThat(node.at("/data/totalRecords").asInt()).isEqualTo(1);
        assertThat(node.at("/data/records/0/id").asLong()).isEqualTo(active);
    }
}
