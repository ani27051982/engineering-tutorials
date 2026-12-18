package com.tutorials.architectures.sim;

import java.util.PriorityQueue;

/**
 * A discrete-event scheduler on a virtual clock (microseconds). Events at the same time run
 * in the order they were scheduled, so a run is fully deterministic.
 *
 * @author Animesh Kumar Dubey
 */
public final class Engine {

    private record Event(long time, long seq, Runnable action) {
    }

    private final PriorityQueue<Event> queue = new PriorityQueue<>((a, b) ->
            a.time() != b.time() ? Long.compare(a.time(), b.time()) : Long.compare(a.seq(), b.seq()));
    private long now;
    private long seq;
    private long processed;

    /** @return the current virtual time in microseconds */
    public long now() {
        return now;
    }

    /** @return events run so far */
    public long processed() {
        return processed;
    }

    /**
     * Schedules an action at an absolute time (the past means now).
     *
     * @param time   when
     * @param action what
     */
    public void at(long time, Runnable action) {
        queue.add(new Event(Math.max(time, now), seq++, action));
    }

    /**
     * Schedules an action after a delay.
     *
     * @param delay  microseconds, at least 0
     * @param action what
     */
    public void after(long delay, Runnable action) {
        at(now + Math.max(0, delay), action);
    }

    /**
     * Runs events up to and including the given time.
     *
     * @param end the last time
     */
    public void runUntil(long end) {
        while (!queue.isEmpty() && queue.peek().time() <= end) {
            Event e = queue.poll();
            now = e.time();
            processed++;
            e.action().run();
        }
        now = Math.max(now, end);
    }
}
