package com.insurance.insurancemgmt.integration.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.insurance.insurancemgmt.integration.config.IntegrationProperties;
import com.insurance.insurancemgmt.integration.config.PartnerRegistry;
import com.insurance.insurancemgmt.integration.envelope.EnvelopeValidator;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.time.Clock;

/**
 * Wires the M3 partner trust layer behind
 * {@code app.integration.enabled=true} and registers a dedicated security
 * filter chain for {@code /api/partner/**} and
 * {@code /internal/integration/**} ordered ahead of the existing JWT chain
 * (ADR-0003). The JWT chain itself is untouched.
 */
@Configuration
@ConditionalOnProperty(name = "app.integration.enabled", havingValue = "true")
public class PartnerSecurityConfig {

    @Bean
    PartnerHmacSigner partnerHmacSigner() {
        return new PartnerHmacSigner();
    }

    @Bean
    ReplayGuard partnerReplayGuard(Clock clock) {
        return new InMemoryPartnerReplayGuard(
                clock, PartnerRequestVerifier.DEFAULT_TIMESTAMP_WINDOW, 50_000);
    }

    @Bean
    PartnerRequestVerifier partnerRequestVerifier(PartnerRegistry partnerRegistry,
                                                  PartnerHmacSigner partnerHmacSigner,
                                                  ReplayGuard partnerReplayGuard,
                                                  Clock clock) {
        return new PartnerRequestVerifier(partnerRegistry, partnerHmacSigner,
                partnerReplayGuard, clock, PartnerRequestVerifier.DEFAULT_TIMESTAMP_WINDOW);
    }

    @Bean
    LambdaRequestVerifier lambdaRequestVerifier(PartnerHmacSigner partnerHmacSigner,
                                                ReplayGuard replayGuard,
                                                Clock clock,
                                                IntegrationProperties properties) {
        return new LambdaRequestVerifier(
                partnerHmacSigner,
                replayGuard,
                clock,
                PartnerRequestVerifier.DEFAULT_TIMESTAMP_WINDOW,
                properties.lambda().keyId(),
                properties.lambda().secret());
    }

    @Bean
    PartnerIdentityVerifier partnerIdentityVerifier() {
        return new PartnerIdentityVerifier();
    }

    @Bean
    PartnerErrorWriter partnerErrorWriter(ObjectMapper objectMapper, Clock clock) {
        return new PartnerErrorWriter(objectMapper, clock);
    }

    @Bean
    @Order(1)
    SecurityFilterChain partnerSecurityFilterChain(HttpSecurity http,
                                                   PartnerRequestVerifier verifier,
                                                   LambdaRequestVerifier lambdaVerifier,
                                                   EnvelopeValidator envelopeValidator,
                                                   PartnerIdentityVerifier identityVerifier,
                                                   PartnerErrorWriter errorWriter,
                                                   IntegrationProperties properties) throws Exception {
        // Construct the partner filters inside the chain instead of exposing
        // them as Filter beans: Boot auto-registers every Filter bean with the
        // servlet container, which would run partner authentication globally,
        // outside this chain and outside its /api/partner/** matcher.
        PartnerAuthenticationFilter authenticationFilter =
                new PartnerAuthenticationFilter(verifier, errorWriter, lambdaVerifier,
                        properties.maxRequestBytes());
        PartnerEnvelopeFilter envelopeFilter =
                new PartnerEnvelopeFilter(envelopeValidator, identityVerifier, errorWriter);
        http
                .securityMatcher("/api/partner/**", "/internal/integration/**")
                .csrf(AbstractHttpConfigurer::disable)
                .cors(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) ->
                                errorWriter.write(request, response, new IntegrationException(
                                        IntegrationErrorCode.SIGNATURE_INVALID,
                                        "Partner authentication is required")))
                        .accessDeniedHandler((request, response, accessDeniedException) ->
                                errorWriter.write(request, response, new IntegrationException(
                                        IntegrationErrorCode.IDENTITY_MISMATCH,
                                        "Partner is not authorized for this endpoint"))))
                .authorizeHttpRequests(auth -> auth.anyRequest().hasRole("PARTNER"))
                .addFilterBefore(authenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(envelopeFilter, PartnerAuthenticationFilter.class);
        return http.build();
    }
}
