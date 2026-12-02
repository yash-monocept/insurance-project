package com.insurance.insurancemgmt.policy;

import com.insurance.insurancemgmt.common.exception.AccessDeniedBusinessException;
import com.insurance.insurancemgmt.common.exception.BusinessException;
import com.insurance.insurancemgmt.customer.Customer;
import com.insurance.insurancemgmt.customer.CustomerRepository;
import com.insurance.insurancemgmt.payment.PremiumPaymentRepository;
import com.insurance.insurancemgmt.plan.PolicyPlan;
import com.insurance.insurancemgmt.plan.PolicyPlanRepository;
import com.insurance.insurancemgmt.policy.Policy.PolicyStatus;
import com.insurance.insurancemgmt.policy.dto.PolicyPurchaseRequest;
import com.insurance.insurancemgmt.product.InsuranceProduct;
import com.insurance.insurancemgmt.user.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Policy lifecycle (SRS 14, PLC-RUL-001..007) and purchase rules (POL-BR, CUS-BR-003).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PolicyServiceTest {

    private static final String EMAIL = "buyer@example.com";

    @Mock private PolicyRepository policyRepository;
    @Mock private CustomerRepository customerRepository;
    @Mock private PolicyPlanRepository planRepository;
    @Mock private PremiumPaymentRepository paymentRepository;

    @InjectMocks private PolicyServiceImpl policyService;

    private Customer customer;
    private PolicyPlan plan;

    @BeforeEach
    void setUp() {
        User user = new User();
        user.setId(1L);
        user.setEmail(EMAIL);
        user.setFullName("Buyer");

        customer = new Customer();
        customer.setId(10L);
        customer.setUser(user);
        customer.setDateOfBirth(LocalDate.of(1990, 1, 1));
        customer.setAddress("1 Street");
        customer.setCity("Pune");
        customer.setState("MH");
        customer.setPinCode("411001");
        customer.setNomineeName("Nominee");
        customer.setNomineeRelation("Spouse");

        InsuranceProduct product = new InsuranceProduct();
        product.setId(1L);
        product.setProductName("Health");
        product.setProductType(InsuranceProduct.ProductType.HEALTH);
        product.setActive(true);

        plan = new PolicyPlan();
        plan.setId(5L);
        plan.setProduct(product);
        plan.setPlanName("Basic");
        plan.setCoverageAmount(new BigDecimal("100000"));
        plan.setPremiumAmount(new BigDecimal("5000"));
        plan.setPremiumType(PolicyPlan.PremiumType.ANNUAL);
        plan.setDurationYears(2);
        plan.setActive(true);

        when(customerRepository.findByUser_Email(EMAIL)).thenReturn(Optional.of(customer));
        when(planRepository.findById(5L)).thenReturn(Optional.of(plan));
        when(policyRepository.save(any(Policy.class))).thenAnswer(inv -> inv.getArgument(0));
        when(policyRepository.findExpiredPolicies(any(), any(), any())).thenReturn(List.of());
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken(EMAIL, null, "ROLE_CUSTOMER"));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private Policy pendingPolicy() {
        Policy policy = new Policy();
        policy.setPolicyNumber("POL-1");
        policy.setCustomer(customer);
        policy.setPlan(plan);
        policy.setStartDate(LocalDate.now());
        policy.setEndDate(LocalDate.now().plusYears(2));
        policy.setPolicyStatus(PolicyStatus.PENDING_PAYMENT);
        policy.setTotalPremiumPaid(BigDecimal.ZERO);
        return policy;
    }

    @Test
    void purchaseCreatesPendingPaymentPolicyWithDerivedEndDate() {
        LocalDate start = LocalDate.now().plusDays(3);

        var response = policyService.purchasePolicy(new PolicyPurchaseRequest(5L, start));

        assertThat(response.getPolicyStatus()).isEqualTo("PENDING_PAYMENT");
        assertThat(response.getStartDate()).isEqualTo(start);
        assertThat(response.getEndDate()).isEqualTo(start.plusYears(2));
        assertThat(response.getTotalPremiumPaid()).isEqualByComparingTo("0");
        assertThat(response.getPolicyNumber()).startsWith("POL-");
    }

    @Test
    void purchaseFromInactivePlanIsRejected() {
        plan.setActive(false);
        assertThatThrownBy(() -> policyService.purchasePolicy(new PolicyPurchaseRequest(5L, LocalDate.now())))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo("INACTIVE_PLAN");
        verify(policyRepository, never()).save(any());
    }

    @Test
    void purchaseWithIncompleteProfileIsRejected() {
        customer.setNomineeName(null);
        assertThatThrownBy(() -> policyService.purchasePolicy(new PolicyPurchaseRequest(5L, LocalDate.now())))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo("PROFILE_INCOMPLETE");
    }

    @Test
    void paymentBelowPremiumDoesNotActivate() {
        Policy policy = pendingPolicy();
        policyService.activatePolicyAfterPayment(policy, new BigDecimal("4999.99"));

        assertThat(policy.getPolicyStatus()).isEqualTo(PolicyStatus.PENDING_PAYMENT);
        assertThat(policy.getTotalPremiumPaid()).isEqualByComparingTo("4999.99");
    }

    @Test
    void paymentEqualToPremiumActivates() {
        Policy policy = pendingPolicy();
        policyService.activatePolicyAfterPayment(policy, new BigDecimal("5000"));

        assertThat(policy.getPolicyStatus()).isEqualTo(PolicyStatus.ACTIVE);
    }

    @Test
    void cancelledPolicyCannotBeReactivatedByPayment() {
        Policy policy = pendingPolicy();
        policy.setPolicyStatus(PolicyStatus.CANCELLED);

        assertThatThrownBy(() -> policyService.activatePolicyAfterPayment(policy, new BigDecimal("5000")))
                .isInstanceOf(BusinessException.class);
        assertThat(policy.getPolicyStatus()).isEqualTo(PolicyStatus.CANCELLED);
    }

    @Test
    void cancellingTwiceIsRejected() {
        Policy policy = pendingPolicy();
        policy.setPolicyStatus(PolicyStatus.CANCELLED);
        when(policyRepository.findById(7L)).thenReturn(Optional.of(policy));

        assertThatThrownBy(() -> policyService.cancelPolicy(7L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo("ALREADY_CANCELLED");
    }

    @Test
    void expirySweepMarksOverduePolicies() {
        Policy overdue = pendingPolicy();
        overdue.setPolicyStatus(PolicyStatus.ACTIVE);
        overdue.setEndDate(LocalDate.now().minusDays(1));
        when(policyRepository.findExpiredPolicies(any(), any(), any())).thenReturn(List.of(overdue));

        assertThat(policyService.expirePolicies()).isEqualTo(1);
        assertThat(overdue.getPolicyStatus()).isEqualTo(PolicyStatus.EXPIRED);
    }

    @Test
    void customerCannotViewAnotherCustomersPolicy() {
        Policy policy = pendingPolicy();
        when(policyRepository.findById(7L)).thenReturn(Optional.of(policy));
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("intruder@example.com", null, "ROLE_CUSTOMER"));

        assertThatThrownBy(() -> policyService.getPolicyById(7L))
                .isInstanceOf(AccessDeniedBusinessException.class);
    }
}
