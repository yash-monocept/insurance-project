package com.insurance.insurancemgmt.integration.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.insurance.insurancemgmt.integration.client.PartnerClient;
import com.insurance.insurancemgmt.integration.client.resilience.PartnerResilienceRegistry;
import com.insurance.insurancemgmt.integration.envelope.EnvelopeValidator;
import com.insurance.insurancemgmt.integration.metrics.IntegrationMetrics;
import com.insurance.insurancemgmt.integration.persistence.IdempotencyService;
import com.insurance.insurancemgmt.integration.persistence.IntegrationMessageService;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestService;
import com.insurance.insurancemgmt.integration.security.PartnerErrorWriter;
import com.insurance.insurancemgmt.integration.security.PartnerRequestVerifier;
import com.insurance.insurancemgmt.integration.security.ReplayGuard;
import com.insurance.insurancemgmt.integration.web.CorrelationIdFilter;
import com.insurance.insurancemgmt.integration.web.CallbackIngressController;
import com.insurance.insurancemgmt.integration.web.CallbackIngressService;
import com.insurance.insurancemgmt.integration.web.IntegrationExceptionHandler;
import com.insurance.insurancemgmt.integration.web.SubmitClaimSurveyService;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Default state (app.integration.enabled=false): integration beans, security
 * chain, correlation filter and seeding are absent; partner paths fall through
 * to the existing JWT chain with its existing error shape. JPA entities stay
 * mapped but no integration data is touched.
 */
@SpringBootTest
@AutoConfigureMockMvc
class PartnerFeatureFlagIntegrationTest {

    @Autowired private ApplicationContext context;
    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private PartnerRepository partnerRepository;
    @Autowired private EntityManagerFactory entityManagerFactory;

    @Test
    void noIntegrationBeansSecurityChainOrFilterAreActiveByDefault() {
        assertThat(context.getBeansOfType(IntegrationProperties.class)).isEmpty();
        assertThat(context.getBeansOfType(EnvelopeValidator.class)).isEmpty();
        assertThat(context.getBeansOfType(PartnerRegistry.class)).isEmpty();
        assertThat(context.getBeansOfType(PartnerSeeder.class)).isEmpty();
        assertThat(context.getBeansOfType(ReplayGuard.class)).isEmpty();
        assertThat(context.getBeansOfType(PartnerRequestVerifier.class)).isEmpty();
        assertThat(context.getBeansOfType(PartnerErrorWriter.class)).isEmpty();
        assertThat(context.getBeansOfType(IntegrationRequestService.class)).isEmpty();
        assertThat(context.getBeansOfType(IntegrationMessageService.class)).isEmpty();
        assertThat(context.getBeansOfType(IdempotencyService.class)).isEmpty();
        assertThat(context.getBeansOfType(PartnerClient.class)).isEmpty();
        assertThat(context.getBeansOfType(PartnerResilienceRegistry.class)).isEmpty();
        assertThat(context.getBeansOfType(SubmitClaimSurveyService.class)).isEmpty();
        assertThat(context.getBeansOfType(IntegrationExceptionHandler.class)).isEmpty();
        assertThat(context.getBeansOfType(CallbackIngressService.class)).isEmpty();
        assertThat(context.getBeansOfType(CallbackIngressController.class)).isEmpty();
        assertThat(context.getBeansOfType(CorrelationIdFilter.class)).isEmpty();
        assertThat(context.getBeansOfType(IntegrationMetrics.class)).isEmpty();
        assertThat(context.containsBean("callbackTimeoutSweeper")).isFalse();
        assertThat(context.containsBean("integrationRecoveryService")).isFalse();
        assertThat(context.containsBean("partnerSecurityFilterChain")).isFalse();
        assertThat(context.containsBean("integrationCorrelationIdFilterRegistration")).isFalse();
        assertThat(context.getBeansOfType(SecurityFilterChain.class)).containsOnlyKeys("filterChain");
    }

    @Test
    void entitiesRemainMappedButNoPartnerIsSeededWhenDisabled() {
        assertThat(entityManagerFactory.getMetamodel().entity(Partner.class)).isNotNull();
        assertThat(partnerRepository.count()).isZero();
    }

    @Test
    void partnerAndInternalPathsUseTheExistingJwtEntryPointWhenDisabled() throws Exception {
        for (String path : new String[]{
                "/api/partner/callbacks/claim-survey",
                "/internal/integration/callbacks/claim-survey",
                "/api/integration/claim-surveys",
                "/internal/integration/callbacks"}) {
            MvcResult result = mockMvc.perform(post(path)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andReturn();

            assertThat(result.getResponse().getStatus()).isEqualTo(401);
            assertThat(result.getResponse().getContentType()).startsWith(MediaType.APPLICATION_JSON_VALUE);
            assertThat(result.getResponse().getHeader(CorrelationIdFilter.HEADER)).isNull();
            JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
            assertThat(body.path("statusCode").asInt()).isEqualTo(401);
            assertThat(body.path("errorType").asText()).isEqualTo("UNAUTHORIZED");
            assertThat(body.path("path").asText()).isEqualTo(path);
            assertThat(body.path("error").isMissingNode()).isTrue();
        }
    }
}
