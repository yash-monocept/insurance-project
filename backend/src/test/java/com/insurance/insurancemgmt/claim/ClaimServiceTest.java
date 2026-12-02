package com.insurance.insurancemgmt.claim;

import com.insurance.insurancemgmt.claim.Claim.ClaimStatus;
import com.insurance.insurancemgmt.claim.dto.ClaimDecisionRequest;
import com.insurance.insurancemgmt.claim.dto.ClaimRecommendationRequest;
import com.insurance.insurancemgmt.claim.dto.ClaimRequest;
import com.insurance.insurancemgmt.claim.dto.ClaimReviewRequest;
import com.insurance.insurancemgmt.common.exception.AccessDeniedBusinessException;
import com.insurance.insurancemgmt.common.exception.BusinessException;
import com.insurance.insurancemgmt.customer.Customer;
import com.insurance.insurancemgmt.customer.CustomerRepository;
import com.insurance.insurancemgmt.history.ClaimStatusHistory;
import com.insurance.insurancemgmt.history.ClaimStatusHistoryRepository;
import com.insurance.insurancemgmt.plan.PolicyPlan;
import com.insurance.insurancemgmt.policy.Policy;
import com.insurance.insurancemgmt.policy.Policy.PolicyStatus;
import com.insurance.insurancemgmt.policy.PolicyRepository;
import com.insurance.insurancemgmt.user.User;
import com.insurance.insurancemgmt.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Claim lifecycle (SRS 15, CLC-RUL-001..008) and claim validation (SRS 17.7).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ClaimServiceTest {

    private static final String CUSTOMER_EMAIL = "owner@example.com";

    @Mock private ClaimRepository claimRepository;
    @Mock private ClaimDocumentRepository claimDocumentRepository;
    @Mock private ClaimStatusHistoryRepository historyRepository;
    @Mock private PolicyRepository policyRepository;
    @Mock private CustomerRepository customerRepository;
    @Mock private UserRepository userRepository;

    @InjectMocks private ClaimServiceImpl claimService;

    private Customer owner;
    private Policy policy;

    @BeforeEach
    void setUp() {
        User ownerUser = new User();
        ownerUser.setId(1L);
        ownerUser.setEmail(CUSTOMER_EMAIL);
        ownerUser.setFullName("Owner");
        owner = new Customer();
        owner.setId(10L);
        owner.setUser(ownerUser);

        PolicyPlan plan = new PolicyPlan();
        plan.setCoverageAmount(new BigDecimal("100000"));
        plan.setPremiumAmount(new BigDecimal("5000"));

        policy = new Policy();
        policy.setId(100L);
        policy.setPolicyNumber("POL-1");
        policy.setCustomer(owner);
        policy.setPlan(plan);
        policy.setStartDate(LocalDate.now().minusMonths(1));
        policy.setEndDate(LocalDate.now().plusYears(1));
        policy.setPolicyStatus(PolicyStatus.ACTIVE);

        when(customerRepository.findByUser_Email(CUSTOMER_EMAIL)).thenReturn(Optional.of(owner));
        when(policyRepository.findById(100L)).thenReturn(Optional.of(policy));
        when(claimRepository.save(any(Claim.class))).thenAnswer(inv -> inv.getArgument(0));
        authenticateAs(CUSTOMER_EMAIL, "ROLE_CUSTOMER");
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private void authenticateAs(String email, String role) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(email, null, role));
    }

    private ClaimRequest request(String amount, LocalDate incidentDate) {
        return new ClaimRequest(100L, new BigDecimal(amount), "Hospitalisation", incidentDate,
                "Discharge summary", "MEDICAL", "discharge.pdf");
    }

    private Claim claimIn(ClaimStatus status) {
        Claim claim = new Claim();
        claim.setId(500L);
        claim.setClaimNumber("CLM-1");
        claim.setPolicy(policy);
        claim.setClaimStatus(status);
        when(claimRepository.findById(500L)).thenReturn(Optional.of(claim));
        return claim;
    }

    // ---- submission ----

    @Test
    void submitStartsInSubmittedAndRecordsHistoryAndDocument() {
        var response = claimService.submitClaim(request("2500", LocalDate.now().minusDays(2)));

        assertThat(response.getClaimStatus()).isEqualTo("SUBMITTED");
        assertThat(response.getClaimNumber()).startsWith("CLM-");

        ArgumentCaptor<ClaimStatusHistory> history = ArgumentCaptor.forClass(ClaimStatusHistory.class);
        verify(historyRepository).save(history.capture());
        assertThat(history.getValue().getPreviousStatus()).isNull();
        assertThat(history.getValue().getNewStatus()).isEqualTo(ClaimStatus.SUBMITTED);
        verify(claimDocumentRepository).save(any(ClaimDocument.class));
    }

    @Test
    void claimAmountEqualToCoverageIsAllowed() {
        var response = claimService.submitClaim(request("100000", LocalDate.now()));
        assertThat(response.getClaimStatus()).isEqualTo("SUBMITTED");
    }

    @Test
    void claimAmountAboveCoverageIsRejected() {
        assertThatThrownBy(() -> claimService.submitClaim(request("100000.01", LocalDate.now())))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo("CLAIM_AMOUNT_EXCEEDS_COVERAGE");
        verify(claimRepository, never()).save(any());
    }

    @Test
    void futureIncidentDateIsRejected() {
        assertThatThrownBy(() -> claimService.submitClaim(request("100", LocalDate.now().plusDays(1))))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo("INVALID_INCIDENT_DATE");
    }

    @ParameterizedTest
    @EnumSource(value = PolicyStatus.class, names = {"PENDING_PAYMENT", "CANCELLED", "EXPIRED"})
    void claimsOnNonActivePoliciesAreRejected(PolicyStatus status) {
        policy.setPolicyStatus(status);
        assertThatThrownBy(() -> claimService.submitClaim(request("100", LocalDate.now())))
                .isInstanceOf(BusinessException.class);
        verify(claimRepository, never()).save(any());
    }

    @Test
    void claimOnPolicyPastEndDateIsRejectedEvenIfStillMarkedActive() {
        policy.setEndDate(LocalDate.now().minusDays(1));
        assertThatThrownBy(() -> claimService.submitClaim(request("100", LocalDate.now().minusDays(5))))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo("POLICY_EXPIRED");
        assertThat(policy.getPolicyStatus()).isEqualTo(PolicyStatus.EXPIRED);
    }

    @Test
    void customerCannotClaimAgainstSomeoneElsesPolicy() {
        Customer other = new Customer();
        other.setId(99L);
        when(customerRepository.findByUser_Email(CUSTOMER_EMAIL)).thenReturn(Optional.of(other));

        assertThatThrownBy(() -> claimService.submitClaim(request("100", LocalDate.now())))
                .isInstanceOf(AccessDeniedBusinessException.class);
    }

    // ---- review / recommendation / decision ----

    @Test
    void agentMovesSubmittedClaimToUnderReview() {
        authenticateAs("agent@example.com", "ROLE_AGENT");
        claimIn(ClaimStatus.SUBMITTED);

        var response = claimService.reviewClaim(500L, new ClaimReviewRequest(ClaimStatus.UNDER_REVIEW, "Checking"));

        assertThat(response.getClaimStatus()).isEqualTo("UNDER_REVIEW");
        verify(historyRepository).save(any(ClaimStatusHistory.class));
    }

    @Test
    void reviewRejectsAnyTargetOtherThanUnderReview() {
        authenticateAs("agent@example.com", "ROLE_AGENT");
        claimIn(ClaimStatus.SUBMITTED);

        assertThatThrownBy(() -> claimService.reviewClaim(500L,
                new ClaimReviewRequest(ClaimStatus.APPROVED, "Shortcut")))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo("INVALID_TRANSITION");
    }

    @Test
    void recommendationRequiresUnderReview() {
        authenticateAs("agent@example.com", "ROLE_AGENT");
        claimIn(ClaimStatus.SUBMITTED);

        assertThatThrownBy(() -> claimService.recommendClaim(500L,
                new ClaimRecommendationRequest(ClaimStatus.RECOMMENDED_FOR_APPROVAL, "ok")))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo("INVALID_CLAIM_STATUS");
    }

    @Test
    void recommendationStoresAgentRemarks() {
        authenticateAs("agent@example.com", "ROLE_AGENT");
        Claim claim = claimIn(ClaimStatus.UNDER_REVIEW);

        claimService.recommendClaim(500L,
                new ClaimRecommendationRequest(ClaimStatus.RECOMMENDED_FOR_REJECTION, "Missing bills"));

        assertThat(claim.getClaimStatus()).isEqualTo(ClaimStatus.RECOMMENDED_FOR_REJECTION);
        assertThat(claim.getAgentRemarks()).isEqualTo("Missing bills");
    }

    @Test
    void agentCannotRecommendAFinalStatus() {
        authenticateAs("agent@example.com", "ROLE_AGENT");
        claimIn(ClaimStatus.UNDER_REVIEW);

        assertThatThrownBy(() -> claimService.recommendClaim(500L,
                new ClaimRecommendationRequest(ClaimStatus.APPROVED, "ok")))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo("INVALID_RECOMMENDATION");
    }

    @Test
    void adminDecisionRequiresARecommendation() {
        authenticateAs("admin@example.com", "ROLE_ADMIN");
        claimIn(ClaimStatus.UNDER_REVIEW);

        assertThatThrownBy(() -> claimService.decideClaim(500L,
                new ClaimDecisionRequest(ClaimStatus.APPROVED, "ok")))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo("INVALID_CLAIM_STATUS");
    }

    @Test
    void adminCanApproveRecommendedClaim() {
        authenticateAs("admin@example.com", "ROLE_ADMIN");
        Claim claim = claimIn(ClaimStatus.RECOMMENDED_FOR_APPROVAL);

        claimService.decideClaim(500L, new ClaimDecisionRequest(ClaimStatus.APPROVED, "Approved"));

        assertThat(claim.getClaimStatus()).isEqualTo(ClaimStatus.APPROVED);
        assertThat(claim.getAdminRemarks()).isEqualTo("Approved");
    }

    @Test
    void adminDecisionCannotBeANonFinalStatus() {
        authenticateAs("admin@example.com", "ROLE_ADMIN");
        claimIn(ClaimStatus.RECOMMENDED_FOR_APPROVAL);

        assertThatThrownBy(() -> claimService.decideClaim(500L,
                new ClaimDecisionRequest(ClaimStatus.SUBMITTED, "reset")))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo("INVALID_DECISION");
    }

    @ParameterizedTest
    @EnumSource(value = ClaimStatus.class, names = {"APPROVED", "REJECTED"})
    void terminalClaimsCannotBeModified(ClaimStatus terminal) {
        authenticateAs("admin@example.com", "ROLE_ADMIN");
        claimIn(terminal);

        assertThatThrownBy(() -> claimService.decideClaim(500L,
                new ClaimDecisionRequest(ClaimStatus.APPROVED, "again")))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> claimService.reviewClaim(500L,
                new ClaimReviewRequest(ClaimStatus.UNDER_REVIEW, "again")))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> claimService.recommendClaim(500L,
                new ClaimRecommendationRequest(ClaimStatus.RECOMMENDED_FOR_APPROVAL, "again")))
                .isInstanceOf(BusinessException.class);
        verify(historyRepository, never()).save(any());
    }

    @Test
    void customerCannotViewAnotherCustomersClaim() {
        authenticateAs("intruder@example.com", "ROLE_CUSTOMER");
        claimIn(ClaimStatus.SUBMITTED);

        assertThatThrownBy(() -> claimService.getClaimById(500L))
                .isInstanceOf(AccessDeniedBusinessException.class);
    }
}
