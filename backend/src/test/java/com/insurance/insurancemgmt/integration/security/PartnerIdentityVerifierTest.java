package com.insurance.insurancemgmt.integration.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.insurance.insurancemgmt.integration.envelope.Actor;
import com.insurance.insurancemgmt.integration.envelope.ActorType;
import com.insurance.insurancemgmt.integration.envelope.EnvelopeRequest;
import com.insurance.insurancemgmt.integration.envelope.EnvelopeValidator;
import com.insurance.insurancemgmt.integration.envelope.IntegrationEnvelope;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.envelope.RequestMetadata;
import com.insurance.insurancemgmt.integration.support.IntegrationFixtures;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PartnerIdentityVerifierTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final EnvelopeValidator validator = new EnvelopeValidator();
    private final PartnerIdentityVerifier verifier = new PartnerIdentityVerifier();

    @Test
    void acceptsEnvelopeWhoseAuditIdentityMatchesAuthenticatedPartner() throws Exception {
        IntegrationEnvelope envelope = validEnvelope();

        assertThatCode(() -> verifier.verify("XBANK", envelope)).doesNotThrowAnyException();
        assertThatCode(() -> verifier.verify("xbank", envelope)).doesNotThrowAnyException();
    }

    @Test
    void rejectsCompanyThatDoesNotMatchAuthenticatedPartner() throws Exception {
        IntegrationEnvelope envelope = withMetadata(new RequestMetadata(
                "XBANK_CALLBACK", "OTHER_BANK", new Actor(ActorType.SERVICE, "XBANK:CALLBACK", "PARTNER")));

        assertMismatch(envelope, "XBANK", "request.metadata.company");
    }

    @Test
    void rejectsActorThatIsNotThePartnerCallbackService() throws Exception {
        IntegrationEnvelope userActor = withMetadata(new RequestMetadata(
                "XBANK_CALLBACK", "XBANK", new Actor(ActorType.USER, "XBANK:CALLBACK", "PARTNER")));
        IntegrationEnvelope wrongService = withMetadata(new RequestMetadata(
                "XBANK_CALLBACK", "XBANK", new Actor(ActorType.SERVICE, "OTHER_BANK:CALLBACK", "PARTNER")));
        IntegrationEnvelope wrongRoleId = withMetadata(new RequestMetadata(
                "XBANK_CALLBACK", "XBANK", new Actor(ActorType.SERVICE, "XBANK", "PARTNER")));

        assertMismatch(userActor, "XBANK", "request.metadata.actor");
        assertMismatch(wrongService, "XBANK", "request.metadata.actor");
        assertMismatch(wrongRoleId, "XBANK", "request.metadata.actor");
    }

    @Test
    void rejectsMissingPartnerOrIncompleteEnvelopeWithIdentityMismatch() throws Exception {
        IntegrationEnvelope envelope = validEnvelope();
        IntegrationEnvelope missingMetadata = new IntegrationEnvelope(envelope.header(), null);
        IntegrationEnvelope missingRequest = new IntegrationEnvelope(envelope.header(),
                new EnvelopeRequest(null, envelope.request().payload()));

        assertThatThrownBy(() -> verifier.verify(null, envelope))
                .isInstanceOfSatisfying(IntegrationException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(IntegrationErrorCode.IDENTITY_MISMATCH);
                    assertThat(ex.getCode().httpStatus()).isEqualTo(403);
                });
        assertThatThrownBy(() -> verifier.verify("   ", envelope))
                .isInstanceOf(IntegrationException.class);
        assertThatThrownBy(() -> verifier.verify("XBANK", null))
                .isInstanceOf(IntegrationException.class);
        assertThatThrownBy(() -> verifier.verify("XBANK", missingMetadata))
                .isInstanceOf(IntegrationException.class);
        assertThatThrownBy(() -> verifier.verify("XBANK", missingRequest))
                .isInstanceOf(IntegrationException.class);
        assertThatThrownBy(() -> verifier.verify("XBANK",
                new IntegrationEnvelope(null, envelope.request())))
                .isInstanceOf(IntegrationException.class);
    }

    private void assertMismatch(IntegrationEnvelope envelope, String partnerCode, String field) {
        assertThatThrownBy(() -> verifier.verify(partnerCode, envelope))
                .isInstanceOfSatisfying(IntegrationException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(IntegrationErrorCode.IDENTITY_MISMATCH);
                    assertThat(ex.getCode().httpStatus()).isEqualTo(403);
                    assertThat(ex.isRetryable()).isFalse();
                    assertThat(ex.getCorrelationId()).isEqualTo(
                            envelope.header().correlationId().toString());
                    assertThat(ex.getDetails()).anySatisfy(detail -> {
                        assertThat(detail.field()).isEqualTo(field);
                        assertThat(detail.issue()).isNotBlank();
                    });
                });
    }

    private IntegrationEnvelope validEnvelope() throws Exception {
        return validator.validate(IntegrationFixtures.validResult(mapper));
    }

    private IntegrationEnvelope withMetadata(RequestMetadata metadata) throws Exception {
        IntegrationEnvelope envelope = validEnvelope();
        UUID expectedCorrelation = UUID.fromString("6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d");
        assertThat(envelope.header().correlationId()).isEqualTo(expectedCorrelation);
        return new IntegrationEnvelope(envelope.header(),
                new EnvelopeRequest(metadata, envelope.request().payload()));
    }
}
