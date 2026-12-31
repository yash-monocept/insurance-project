package com.insurance.insurancemgmt.integration.security;

import com.insurance.insurancemgmt.integration.support.MutableClock;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InMemoryPartnerReplayGuardTest {

    private static final Instant T0 = Instant.parse("2026-12-30T10:15:30Z");
    private static final Duration WINDOW = Duration.ofSeconds(300);
    private static final String SIGNATURE = "v1=" + "a".repeat(64);

    @Test
    void acceptsOnceThenRejectsDuplicatesUntilTheSignatureExpires() {
        MutableClock clock = new MutableClock(T0);
        InMemoryPartnerReplayGuard guard = new InMemoryPartnerReplayGuard(clock, WINDOW, 100);

        assertThat(guard.registerIfFresh("key-1", T0, SIGNATURE)).isTrue();
        assertThat(guard.registerIfFresh("key-1", T0, SIGNATURE)).isFalse();

        clock.advance(Duration.ofSeconds(200));
        assertThat(guard.registerIfFresh("key-1", T0, SIGNATURE)).isFalse();

        clock.advance(Duration.ofSeconds(102));
        assertThat(guard.registerIfFresh("key-1", T0, SIGNATURE)).isTrue();
    }

    @Test
    void scopesEntriesByKeyIdAndSignature() {
        MutableClock clock = new MutableClock(T0);
        InMemoryPartnerReplayGuard guard = new InMemoryPartnerReplayGuard(clock, WINDOW, 100);

        assertThat(guard.registerIfFresh("key-1", T0, SIGNATURE)).isTrue();
        assertThat(guard.registerIfFresh("key-2", T0, SIGNATURE)).isTrue();
        assertThat(guard.registerIfFresh("key-1", T0, "v1=" + "b".repeat(64))).isTrue();
        assertThat(guard.trackedCount()).isEqualTo(3);
    }

    @Test
    void boundsMemoryAndEvictsTheSoonestExpiringEntry() {
        MutableClock clock = new MutableClock(T0);
        InMemoryPartnerReplayGuard guard = new InMemoryPartnerReplayGuard(clock, WINDOW, 3);
        String first = "v1=" + "1".repeat(64);
        String second = "v1=" + "2".repeat(64);
        String third = "v1=" + "3".repeat(64);
        String fourth = "v1=" + "4".repeat(64);

        assertThat(guard.registerIfFresh("key", T0, first)).isTrue();
        assertThat(guard.registerIfFresh("key", T0.plusSeconds(1), second)).isTrue();
        assertThat(guard.registerIfFresh("key", T0.plusSeconds(2), third)).isTrue();
        assertThat(guard.registerIfFresh("key", T0.plusSeconds(3), fourth)).isTrue();

        assertThat(guard.trackedCount()).isEqualTo(3);
        assertThat(guard.registerIfFresh("key", T0, first)).isTrue();
        assertThat(guard.trackedCount()).isEqualTo(3);
    }

    @Test
    void concurrentAttemptsAllowExactlyOneWinner() throws Exception {
        MutableClock clock = new MutableClock(T0);
        InMemoryPartnerReplayGuard guard = new InMemoryPartnerReplayGuard(clock, WINDOW, 100);
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    try {
                        ready.countDown();
                        start.await(5, TimeUnit.SECONDS);
                        if (guard.registerIfFresh("key", T0, SIGNATURE)) {
                            accepted.incrementAndGet();
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }
        assertThat(accepted.get()).isEqualTo(1);
        assertThat(guard.trackedCount()).isEqualTo(1);
    }

    @Test
    void rejectsInvalidConfigurationAndNullInputs() {
        MutableClock clock = new MutableClock(T0);
        assertThatThrownBy(() -> new InMemoryPartnerReplayGuard(null, WINDOW))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new InMemoryPartnerReplayGuard(clock, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new InMemoryPartnerReplayGuard(clock, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new InMemoryPartnerReplayGuard(clock, WINDOW, 0))
                .isInstanceOf(IllegalArgumentException.class);

        InMemoryPartnerReplayGuard guard = new InMemoryPartnerReplayGuard(clock, WINDOW);
        assertThatThrownBy(() -> guard.registerIfFresh("key", T0, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> guard.registerIfFresh("key", null, SIGNATURE))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> guard.registerIfFresh(null, T0, SIGNATURE))
                .isInstanceOf(NullPointerException.class);
    }
}
