package hotelbooking.api;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntConsumer;
import java.util.function.IntUnaryOperator;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * P11 Step 6: exponential backoff (100 ms doubling to a 3200 ms ceiling) with full jitter, so clients that failed
 * together do not return together, bounded by a clock-measured deadline covering attempts and waits.
 * Retry only transient failures (timeout, connection, 503), never 400/422; a booking reuses one Idempotency-Key.
 */
public final class Retry {
    public static final int BASE_MS = 100;
    public static final int CEILING_MS = 3200;

    private Retry() {
    }

    /** Full jitter (0 to the ceiling) with a real sleep and the real clock. */
    public static <T> T withBackoff(Supplier<T> operation, int deadlineMs) {
        return withBackoff(operation, deadlineMs, ceiling -> ThreadLocalRandom.current().nextInt(ceiling + 1), Retry::sleep);
    }

    /** Real clock, with caller-supplied wait and sleep. */
    public static <T> T withBackoff(Supplier<T> operation, int deadlineMs, IntUnaryOperator wait, IntConsumer sleep) {
        return withBackoff(operation, deadlineMs, wait, sleep, Retry::monotonicMillis);
    }

    /**
     * Runs operation until it succeeds or the deadline passes, then rethrows the last failure (never a silent null).
     * wait picks the pause for a ceiling, sleep takes it, now reads the clock in ms; tests inject their own.
     */
    public static <T> T withBackoff(Supplier<T> operation, int deadlineMs, IntUnaryOperator wait, IntConsumer sleep,
            LongSupplier now) {
        long start = now.getAsLong();
        int ceiling = BASE_MS;
        while (true) {
            try {
                return operation.get();
            } catch (RuntimeException failure) {
                int pause = wait.applyAsInt(ceiling);
                /* Check before waiting: a wait ending past the deadline is wasted. Elapsed time includes attempts. */
                if (now.getAsLong() - start + pause > deadlineMs) throw failure;
                sleep.accept(pause);
                /* Doubled and capped rather than computed as a power of two, which would overflow an int. */
                ceiling = Math.min(ceiling * 2, CEILING_MS);
            }
        }
    }

    /** Monotonic clock: never jumps back, unlike the wall clock. */
    private static long monotonicMillis() {
        return System.nanoTime() / 1_000_000;
    }

    private static void sleep(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException interrupted) {
            /*
             * Restore the interrupt flag for the thread's owner. The clock-based deadline still ends the loop,
             * but later sleeps return at once, so remaining attempts run back to back.
             */
            Thread.currentThread().interrupt();
        }
    }
}
