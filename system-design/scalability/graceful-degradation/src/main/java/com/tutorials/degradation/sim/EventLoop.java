package com.tutorials.degradation.sim;

import java.util.PriorityQueue;

/**
 * A virtual clock with a queue of timed events. Events at the same time run in the order
 * they were scheduled, so a run is fully determined by its seed.
 *
 * @author Animesh Kumar Dubey
 */
public final class EventLoop {

    private record Event(long at, long seq, Runnable action) {
    }

    private final PriorityQueue<Event> queue = new PriorityQueue<>((a, b) ->
            a.at != b.at ? Long.compare(a.at, b.at) : Long.compare(a.seq, b.seq));
    private long now;
    private long seq;

    /**
     * Schedules an action.
     *
     * @param at     time in microseconds (not before now)
     * @param action what to run
     */
    public void at(long at, Runnable action) {
        queue.add(new Event(Math.max(at, now), seq++, action));
    }

    /**
     * Runs every event due at or before {@code until}, then sets the clock to it.
     *
     * @param until time in microseconds
     */
    public void runUntil(long until) {
        while (!queue.isEmpty() && queue.peek().at <= until) {
            Event e = queue.poll();
            now = e.at;
            e.action.run();
        }
        now = Math.max(now, until);
    }

    /** @return current virtual time in microseconds */
    public long now() {
        return now;
    }

    /** @return events waiting */
    public int pending() {
        return queue.size();
    }
}
