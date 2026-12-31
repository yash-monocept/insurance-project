package com.insurance.insurancemgmt.integration.client;

/**
 * Test seam for retry backoff sleeps.
 */
@FunctionalInterface
public interface Sleeper {

    void sleep(long millis) throws InterruptedException;
}
