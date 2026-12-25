package io.github.wwt1733.relay;

import java.util.concurrent.ThreadLocalRandom;

/** Equal jitter in the upper half of the capped exponential interval. */
public final class Backoff {

    private Backoff() {}

    static final long MAX = 3_600_000L;

    public static long retryMs(int base, int attempt) {
        if (base < 1 || attempt < 1) throw new IllegalArgumentException("invalid retry policy");
        long cap = Math.min(MAX, (long) base << Math.min(20, attempt - 1));
        return ThreadLocalRandom.current().nextLong((cap + 1) / 2, cap + 1);
    }
}
