package com.insurance.insurancemgmt.integration.security;

import java.io.IOException;

/**
 * Raised when an inbound partner or integration request body exceeds the
 * configured maximum size (M12). Callers translate this to the contract
 * {@code PAYLOAD_INVALID} (400) error instead of buffering the whole payload.
 */
public class RequestBodyTooLargeException extends IOException {

    private final int maxBytes;

    public RequestBodyTooLargeException(int maxBytes) {
        super("Request body exceeds the maximum allowed size of " + maxBytes + " bytes");
        this.maxBytes = maxBytes;
    }

    public int getMaxBytes() {
        return maxBytes;
    }
}
