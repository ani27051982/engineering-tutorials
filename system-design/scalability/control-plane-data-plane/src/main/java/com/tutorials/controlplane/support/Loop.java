package com.tutorials.controlplane.support;

import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Does the same work again and again in a thread of its own, with a pause after each round.
 *
 * @author Animesh Kumar Dubey
 */
public final class Loop implements AutoCloseable {

    private final Thread thread;
    private boolean closed;

    /**
     * Starts the loop. The first round comes after the first pause.
     *
     * @param name    name of the thread
     * @param pauseMs asked before every round
     * @param work    one round. If it fails, the next one comes all the same
     * @param log     told about rounds that fail
     */
    public Loop(String name, LongSupplier pauseMs, Runnable work, Consumer<String> log) {
        this.thread = Thread.ofPlatform().daemon().name(name).start(() -> {
            while (pause(pauseMs.getAsLong())) {
                try {
                    work.run();
                } catch (RuntimeException e) {
                    log.accept(Json.write(Json.map("msg", "round failed", "loop", name, "error", e.toString())));
                }
            }
        });
    }

    /** @return false once the loop is closed */
    private synchronized boolean pause(long ms) {
        long until = System.nanoTime() + ms * 1_000_000;
        long left = ms;
        while (!closed && left > 0) {
            try {
                wait(left);
            } catch (InterruptedException e) {
                closed = true;
            }
            left = (until - System.nanoTime() + 999_999) / 1_000_000;
        }
        return !closed;
    }

    /** Lets the present round finish and stops. Afterwards nothing of this loop touches any file. */
    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            notifyAll();
        }
        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
