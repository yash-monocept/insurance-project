package com.insurance.insurancemgmt.integration.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bounded, expiring in-memory replay guard for the single-instance v1
 * deployment (Redis is deliberately not required, ADR-0006).
 *
 * <p>Entries expire after the signing timestamp's validity window, so repeated
 * requests only have to be remembered for as long as they could still pass the
 * timestamp check. The map is bounded to {@code maxEntries}; expired entries
 * are purged first, then the soonest-expiring entry is evicted so a burst can
 * never grow memory without limit. The class is synchronized because check
 * and insert must be atomic.</p>
 */
public class InMemoryPartnerReplayGuard implements ReplayGuard {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(InMemoryPartnerReplayGuard.class);

    private final Clock clock;
    private final Duration window;
    private final int maxEntries;
    private final Map<String, Instant> accepted = new ConcurrentHashMap<>();

    public InMemoryPartnerReplayGuard(Clock clock, Duration window, int maxEntries) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.window = Objects.requireNonNull(window, "window");
        if (window.isZero() || window.isNegative()) {
            throw new IllegalArgumentException("Replay window must be positive");
        }
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("maxEntries must be positive");
        }
        this.maxEntries = maxEntries;
    }

    public InMemoryPartnerReplayGuard(Clock clock, Duration window) {
        this(clock, window, 50_000);
    }

    @Override
    public synchronized boolean registerIfFresh(String keyId, Instant timestamp, String signature) {
        Objects.requireNonNull(keyId, "keyId");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(signature, "signature");

        Instant now = clock.instant();
        String entryKey = entryKey(keyId, signature);
        Instant existingExpiry = accepted.get(entryKey);
        if (existingExpiry != null) {
            if (existingExpiry.isAfter(now)) {
                return false;
            }
            accepted.remove(entryKey);
        }

        purgeExpired(now);
        if (accepted.size() >= maxEntries) {
            evictSoonestExpiry();
        }

        // A request accepted at the edge of the window must remain protected
        // until its timestamp can no longer pass the skew check.
        Instant expiry = timestamp.plus(window).plusSeconds(1);
        accepted.put(entryKey, expiry);
        return true;
    }

    synchronized int trackedCount() {
        return accepted.size();
    }

    private void purgeExpired(Instant now) {
        Iterator<Map.Entry<String, Instant>> iterator = accepted.entrySet().iterator();
        while (iterator.hasNext()) {
            if (!iterator.next().getValue().isAfter(now)) {
                iterator.remove();
            }
        }
    }

    private void evictSoonestExpiry() {
        String oldestKey = null;
        Instant oldestExpiry = null;
        for (Map.Entry<String, Instant> entry : accepted.entrySet()) {
            if (oldestExpiry == null || entry.getValue().isBefore(oldestExpiry)) {
                oldestExpiry = entry.getValue();
                oldestKey = entry.getKey();
            }
        }
        if (oldestKey != null) {
            accepted.remove(oldestKey);
            log.warn("Partner replay guard reached capacity ({} entries); evicted soonest-expiring entry",
                    maxEntries);
        }
    }

    private String entryKey(String keyId, String signature) {
        return keyId + "|" + signature;
    }
}
