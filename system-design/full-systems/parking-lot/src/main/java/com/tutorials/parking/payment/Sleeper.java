package com.tutorials.parking.payment;

/**
 * Where time goes while waiting: the real server sleeps, the simulation adds the time to the
 * current operation's virtual latency and returns at once.
 *
 * @author Animesh Kumar Dubey
 */
public interface Sleeper {

    /**
     * @param micros how long
     */
    void sleep(long micros);

    /** @return a sleeper that really sleeps */
    static Sleeper real() {
        return micros -> {
            try {
                Thread.sleep(micros / 1000, (int) (micros % 1000) * 1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
    }

    /**
     * A sleeper that accumulates virtual time in a per-thread counter.
     */
    final class Virtual implements Sleeper {
        private final ThreadLocal<long[]> spent = ThreadLocal.withInitial(() -> new long[1]);

        @Override
        public void sleep(long micros) {
            spent.get()[0] += micros;
        }

        /** @return time spent since the last reset, and resets it */
        public long take() {
            long v = spent.get()[0];
            spent.get()[0] = 0;
            return v;
        }
    }
}
