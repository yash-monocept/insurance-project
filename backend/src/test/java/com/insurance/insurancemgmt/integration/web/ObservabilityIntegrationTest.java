package com.insurance.insurancemgmt.integration.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.insurance.insurancemgmt.integration.metrics.IntegrationMetrics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * M11 observability checks: health is public, metrics are ADMIN-only, the
 * integration metrics bean is absent while the feature flag is off, and the
 * console log pattern carries the MDC correlation id.
 */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability
class ObservabilityIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ApplicationContext context;

    @Value("${logging.pattern.console}")
    private String consoleLogPattern;

    @Test
    void healthEndpointIsPublic() throws Exception {
        MvcResult result = mockMvc.perform(get("/actuator/health")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.path("status").asText()).isEqualTo("UP");
    }

    @Test
    void metricsEndpointsRequireAdminRole() throws Exception {
        MvcResult anonymous = mockMvc.perform(get("/actuator/prometheus")).andReturn();
        assertThat(anonymous.getResponse().getStatus()).isEqualTo(401);

        String customerToken = login("customer1@example.com", "Cust@123");
        MvcResult customer = mockMvc.perform(get("/actuator/prometheus")
                        .header("Authorization", "Bearer " + customerToken))
                .andReturn();
        assertThat(customer.getResponse().getStatus()).isEqualTo(403);

        MvcResult customerMetrics = mockMvc.perform(get("/actuator/metrics")
                        .header("Authorization", "Bearer " + customerToken))
                .andReturn();
        assertThat(customerMetrics.getResponse().getStatus()).isEqualTo(403);

        String adminToken = login("admin@insurance.com", "Admin@123");
        MvcResult admin = mockMvc.perform(get("/actuator/prometheus")
                        .header("Authorization", "Bearer " + adminToken))
                .andReturn();
        assertThat(admin.getResponse().getStatus()).isEqualTo(200);
        assertThat(admin.getResponse().getContentType())
                .startsWith(MediaType.TEXT_PLAIN_VALUE);
        assertThat(admin.getResponse().getContentAsString())
                .contains("jvm_memory_used_bytes");
    }

    @Test
    void integrationMetricsBeanIsAbsentWhenFeatureDisabled() {
        assertThat(context.getBeansOfType(IntegrationMetrics.class)).isEmpty();
        assertThat(context.getBeansOfType(CallbackTimeoutSweeper.class)).isEmpty();
    }

    @Test
    void consoleLogPatternIncludesCorrelationIdMdc() {
        assertThat(consoleLogPattern).contains("%X{correlationId:-}");
    }

    private String login(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(
                                Map.of("email", email, "password", password))))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        return body.path("data").path("token").asText();
    }
}
