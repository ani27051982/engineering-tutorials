// Author: Animesh Kumar Dubey
package com.tutorials.pool.system;

/**
 * Runs a {@link PoolSystem}'s scheduler in step with the wall clock, for the HTTP server.
 *
 * <p>One daemon thread holds the system's monitor while it runs every task that is due,
 * then waits on the same monitor until the next task is due or another thread schedules
 * something (HTTP handlers call {@code notifyAll} after starting a query). Waiting clients
 * wait on the monitor too and are woken after each batch. A handler also runs what is due
 * before it starts its own statement, so pool and database code runs on the driver and on the
 * handler threads, but always under this one lock: one at a time, as in the simulation.
 *
 * @author Animesh Kumar Dubey
 */
public final class RealTimeDriver {

    private final PoolSystem system;
    private final long startNanos = System.nanoTime();
    private final Thread thread;
    private volatile boolean running = true;

    /**
     * @param system the system to drive (its scheduler should be at 0)
     */
    public RealTimeDriver(PoolSystem system) {
        this.system = system;
        this.thread = new Thread(this::loop, "pool-driver");
        thread.setDaemon(true);
    }

    /** Starts the driver thread. */
    public void start() {
        thread.start();
    }

    /** Stops the driver thread. */
    public void stop() {
        running = false;
        synchronized (system) {
            system.notifyAll();
        }
        try {
            thread.join(2_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** @return microseconds since the driver was created (the scheduler's clock) */
    public long nowMicros() {
        return (System.nanoTime() - startNanos) / 1000;
    }

    private void loop() {
        synchronized (system) {
            while (running) {
                system.scheduler().runUntil(nowMicros());
                system.notifyAll();
                long next = system.scheduler().nextTime();
                long waitMicros = next == Long.MAX_VALUE ? 50_000 : Math.max(0, next - nowMicros());
                if (waitMicros > 0) {
                    try {
                        system.wait(Math.min(waitMicros / 1000, 50), (int) (waitMicros % 1000) * 1000);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }
    }
}
