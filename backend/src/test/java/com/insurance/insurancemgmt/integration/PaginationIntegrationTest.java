package com.insurance.insurancemgmt.integration;

import com.insurance.insurancemgmt.support.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Pagination, sorting and filtering (SRS 26): AC-025..AC-029, EXC-017, EXC-018.
 * Exercised against every admin-visible list API.
 */
class PaginationIntegrationTest extends IntegrationTestSupport {

    private static final String[] ADMIN_LISTS = {
            "/api/admin/users", "/api/customers", "/api/admin/products", "/api/plans",
            "/api/policies", "/api/payments", "/api/claims"
    };

    @ParameterizedTest
    @ValueSource(strings = {"/api/admin/users", "/api/customers", "/api/admin/products", "/api/plans",
            "/api/policies", "/api/payments", "/api/claims"})
    void defaultPaginationAndMetadataArePresent(String path) throws Exception {
        send(get(path), adminToken(), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records", notNullValue()))
                .andExpect(jsonPath("$.data.currentPage").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(10))
                .andExpect(jsonPath("$.data.records.length()", lessThanOrEqualTo(10)))
                .andExpect(jsonPath("$.data.totalRecords", notNullValue()))
                .andExpect(jsonPath("$.data.totalPages", notNullValue()))
                .andExpect(jsonPath("$.data.lastPage", notNullValue()))
                .andExpect(jsonPath("$.data.sortField").value("createdDate"))
                .andExpect(jsonPath("$.data.sortDirection").value("desc"));
    }

    @Test
    void invalidPaginationIsRejectedOnEveryList() throws Exception {
        String admin = adminToken();
        for (String path : ADMIN_LISTS) {
            for (String query : new String[]{"?page=0", "?page=-1", "?size=0", "?size=101", "?page=abc"}) {
                send(get(path + query), admin, null).andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.statusCode").value(400));
            }
        }
    }

    @Test
    void invalidSortingIsRejectedOnEveryList() throws Exception {
        String admin = adminToken();
        for (String path : ADMIN_LISTS) {
            send(get(path + "?sortField=password"), admin, null)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorType").value("INVALID_SORTING"));
            send(get(path + "?sortDir=up"), admin, null).andExpect(status().isBadRequest());
        }
    }

    @Test
    void maximumPageSizeIsAccepted() throws Exception {
        send(get("/api/admin/users?size=100"), adminToken(), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pageSize").value(100));
    }

    @Test
    void sortingAndFilteringCombineWithPagination() throws Exception {
        send(get("/api/admin/users?role=AGENT&sortField=email&sortDir=asc&size=1"), adminToken(), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records.length()").value(1))
                .andExpect(jsonPath("$.data.records[0].role").value("AGENT"))
                .andExpect(jsonPath("$.data.sortField").value("email"))
                .andExpect(jsonPath("$.data.sortDirection").value("asc"));

        send(get("/api/admin/products?type=HEALTH&active=true"), adminToken(), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].productType").value("HEALTH"));
    }

    @Test
    void keywordSearchRunsOnTheServerAcrossAllPages() throws Exception {
        String customer = customerWithProfile();
        long policyId = activePolicy(customer, activePlan());
        long claimId = submitClaim(customer, policyId);
        String admin = adminToken();
        String policyNumber = body(send(get("/api/policies/" + policyId), admin, null)).at("/data/policyNumber").asText();
        String claimNumber = body(send(get("/api/claims/" + claimId), admin, null)).at("/data/claimNumber").asText();

        send(get("/api/policies?keyword=" + policyNumber), admin, null)
                .andExpect(jsonPath("$.data.totalRecords").value(1))
                .andExpect(jsonPath("$.data.records[0].id").value(policyId));
        send(get("/api/claims?keyword=" + claimNumber.toLowerCase()), admin, null)
                .andExpect(jsonPath("$.data.totalRecords").value(1))
                .andExpect(jsonPath("$.data.records[0].id").value(claimId));
        send(get("/api/payments?keyword=" + policyNumber), admin, null)
                .andExpect(jsonPath("$.data.totalRecords").value(1))
                .andExpect(jsonPath("$.data.records[0].policyNumber").value(policyNumber));
        send(get("/api/policies?keyword=no-such-policy-xyz"), admin, null)
                .andExpect(jsonPath("$.data.totalRecords").value(0));
    }

    @Test
    void customerCanFilterOwnPoliciesByStatus() throws Exception {
        String customer = customerWithProfile();
        long planId = activePlan();
        long active = activePolicy(customer, planId);
        purchase(customer, planId);

        send(get("/api/policies/me?status=ACTIVE"), customer, null)
                .andExpect(jsonPath("$.data.totalRecords").value(1))
                .andExpect(jsonPath("$.data.records[0].id").value(active));
        send(get("/api/policies/me"), customer, null)
                .andExpect(jsonPath("$.data.totalRecords").value(2));
    }

    @Test
    void invalidEnumFilterReturns400() throws Exception {
        send(get("/api/claims?status=BOGUS"), adminToken(), null).andExpect(status().isBadRequest());
        send(get("/api/admin/users?role=SUPERUSER"), adminToken(), null).andExpect(status().isBadRequest());
    }
}
