package com.insurance.insurancemgmt.integration.client.xbank.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * X Bank submit response DTO (partner-owned shape). Kept inside the
 * anti-corruption layer package and mapped to an internal type before use.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record XBankSubmitResponse(String partnerReference) {
}
