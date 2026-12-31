package com.insurance.insurancemgmt.integration.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.insurance.insurancemgmt.integration.config.Partner;
import com.insurance.insurancemgmt.integration.config.PartnerRepository;
import com.insurance.insurancemgmt.integration.persistence.IdempotencyKeyRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationMessageRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatusHistoryRepository;
import com.insurance.insurancemgmt.integration.support.IntegrationFixtures;
import com.insurance.insurancemgmt.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * M12 per-partner rollout flag: with {@code XBANK_ENABLED=false} the partner
 * is still seeded for audit/configuration but treated exactly like an unknown
 * partner on submit, with no integration rows persisted and no partner call.
 */
@SpringBootTest(properties = {
        "app.integration.enabled=true",
        "spring.datasource.url=jdbc:h2:mem:partner_rollout_test;MODE=PostgreSQL;"
                + "DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;NON_KEYWORDS=USER,VALUE",
        "XBANK_ENABLED=false",
        "XBANK_ACTIVE_KEY_SECRET=active-secret-for-test"
})
@AutoConfigureMockMvc
class PartnerRolloutIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private PartnerRepository partnerRepository;
    @Autowired private IntegrationRequestRepository requestRepository;
    @Autowired private IntegrationStatusHistoryRepository historyRepository;
    @Autowired private IdempotencyKeyRepository idempotencyKeyRepository;
    @Autowired private IntegrationMessageRepository messageRepository;
    @Autowired private UserRepository userRepository;

    @Test
    void disabledPartnerIsSeededButSubmitRejectsItAsUnknownPartnerWithoutPersisting() throws Exception {
        Partner partner = partnerRepository.findByCodeIgnoreCase("XBANK").orElseThrow();
        assertThat(partner.getEnabled()).isFalse();

        String token = adminToken();
        ObjectNode envelope = IntegrationFixtures.validRequest(objectMapper);
        ((ObjectNode) envelope.path("header")).put("messageId", UUID.randomUUID().toString());
        ((ObjectNode) envelope.path("header")).put("correlationId", UUID.randomUUID().toString());
        ((ObjectNode) envelope.path("header")).put("idempotencyKey", "survey-req:" + UUID.randomUUID());
        ((ObjectNode) envelope.path("request").path("metadata").path("actor"))
                .put("type", "USER")
                .put("id", Long.toString(userRepository.findByEmail("admin@insurance.com")
                        .orElseThrow().getId()))
                .put("role", "ADMIN");

        MvcResult result = mockMvc.perform(post("/api/integration/claim-surveys")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(envelope)))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.path("error").path("code").asText()).isEqualTo("UNKNOWN_PARTNER");
        assertThat(requestRepository.count()).isZero();
        assertThat(historyRepository.count()).isZero();
        assertThat(idempotencyKeyRepository.count()).isZero();
        assertThat(messageRepository.count()).isZero();
    }

    private String adminToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(
                                Map.of("identifier", "admin@insurance.com", "password", "Admin@123"))))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        return body.path("data").path("token").asText();
    }
}
