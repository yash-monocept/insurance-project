package com.insurance.insurancemgmt.authentication;

/**
 * Produces one-time passcodes. Kept behind an interface so tests can plug in a
 * predictable code instead of reading it from the logs.
 */
public interface OtpGenerator {
    String generate();
}
