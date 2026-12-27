package com.tutorials.saga.system;

/**
 * Runs a {@link SagaSystem}'s scheduler in step with the wall clock, for the HTTP server.
 *
 * <p>One daemon thread holds the system's monitor while it runs every task that is due,
 * then waits on the same monitor until the next task is due or another thread schedules
 * something (HTTP handlers call {@code notifyAll} after starting a saga). Waiting clients
 * wait on the monitor too and are woken after each batch. HTTP handlers also run the tasks
 * that are due before they act, under the same monitor. So saga code runs on one thread at a
 * time and in time order, exactly as in the simulation, though not always on this thread.
 *
 * @author Animesh Kumar Dubey
 */
public final class RealTimeDriver {

    private final SagaSystem system;
    private final long startNanos = System.nanoTime();
    private final Thread thread;
    private volatile boolean running = true;

    /**
     * @param system the system to drive (its scheduler should be at 0)
     */
    public RealTimeDriver(SagaSystem system) {
        this.system = system;
        this.thread = new Thread(this::loop, "saga-driver");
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
