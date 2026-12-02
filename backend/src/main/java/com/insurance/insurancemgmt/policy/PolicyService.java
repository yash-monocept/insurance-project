package com.insurance.insurancemgmt.policy;

import com.insurance.insurancemgmt.common.dto.PageResponse;
import com.insurance.insurancemgmt.policy.dto.PolicyIssueRequest;
import com.insurance.insurancemgmt.policy.dto.PolicyPurchaseRequest;
import com.insurance.insurancemgmt.policy.dto.PolicyResponse;

import java.math.BigDecimal;

/**
 * Contract for the policy lifecycle: purchase/issue, ownership-aware reads,
 * cancellation, activation after premium payment and the expiry sweep.
 */
public interface PolicyService {

    PolicyResponse purchasePolicy(PolicyPurchaseRequest request);

    PolicyResponse issuePolicy(PolicyIssueRequest request);

    PolicyResponse getPolicyById(Long id);

    PageResponse<PolicyResponse> getMyPolicies(int page, int size, String sortField, String sortDir,
                                               Policy.PolicyStatus status);

    PageResponse<PolicyResponse> getPoliciesByCustomer(Long customerId, int page, int size,
                                                       String sortField, String sortDir,
                                                       Policy.PolicyStatus status);

    PageResponse<PolicyResponse> getAllPolicies(int page, int size, String sortField, String sortDir,
                                                Policy.PolicyStatus status, String productType,
                                                Long customerId, String keyword);

    PolicyResponse cancelPolicy(Long id);

    void activatePolicyAfterPayment(Policy policy, BigDecimal amount);

    int expirePolicies();
}
