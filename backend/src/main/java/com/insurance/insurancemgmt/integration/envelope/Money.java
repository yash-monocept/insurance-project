package com.insurance.insurancemgmt.integration.envelope;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * Money as a decimal string with two fraction digits and an ISO-4217 currency.
 * Never a JSON number, to avoid floating-point rounding on either side.
 */
public record Money(
        @NotNull @Pattern(regexp = "^(0|[1-9][0-9]{0,11})\\.[0-9]{2}$") String amount,
        @NotNull @Pattern(regexp = "^[A-Z]{3}$") String currency) {
}
