package com.insurance.insurancemgmt.claim;

import com.insurance.insurancemgmt.claim.Claim.ClaimStatus;
import com.insurance.insurancemgmt.claim.dto.ClaimDecisionRequest;
import com.insurance.insurancemgmt.claim.dto.ClaimDocumentResponse;
import com.insurance.insurancemgmt.claim.dto.ClaimRecommendationRequest;
import com.insurance.insurancemgmt.claim.dto.ClaimRequest;
import com.insurance.insurancemgmt.claim.dto.ClaimResponse;
import com.insurance.insurancemgmt.claim.dto.ClaimReviewRequest;
import com.insurance.insurancemgmt.common.dto.PageResponse;

import java.util.List;

/**
 * Contract for the claim lifecycle: submission, agent review/recommendation
 * and admin decision. Controllers depend on this abstraction rather than the
 * implementation so the workflow can be replaced or decorated (for example
 * with fraud checks) without changing callers.
 */
public interface ClaimService {

    ClaimResponse submitClaim(ClaimRequest request);

    ClaimResponse getClaimById(Long id);

    PageResponse<ClaimResponse> getMyClaims(int page, int size, String sortField, String sortDir,
                                            ClaimStatus status);

    PageResponse<ClaimResponse> getClaimsByCustomer(Long customerId, int page, int size,
                                                    String sortField, String sortDir, ClaimStatus status);

    PageResponse<ClaimResponse> getAllClaims(int page, int size, String sortField, String sortDir,
                                             ClaimStatus status, Long customerId, String keyword);

    ClaimResponse reviewClaim(Long id, ClaimReviewRequest request);

    ClaimResponse recommendClaim(Long id, ClaimRecommendationRequest request);

    ClaimResponse decideClaim(Long id, ClaimDecisionRequest request);

    List<ClaimDocumentResponse> getClaimDocuments(Long claimId);
}
