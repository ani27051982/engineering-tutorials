package com.tutorials.changelog.sim;

import java.util.PriorityQueue;

/**
 * Runs actions in time order on a clock that jumps from one action to the next. Actions at the
 * same time run in the order they were added, so a run is repeatable.
 *
 * @author Animesh Kumar Dubey
 */
final class EventLoop {

    private record Event(long at, long number, Runnable action) {
    }

    private final PriorityQueue<Event> queue = new PriorityQueue<>((a, b) ->
            a.at() != b.at() ? Long.compare(a.at(), b.at()) : Long.compare(a.number(), b.number()));
    private long now;
    private long added;

    /** @return current time in microseconds */
    long now() {
        return now;
    }

    /**
     * Schedules an action.
     *
     * @param delay  microseconds from now
     * @param action what to do
     */
    void after(long delay, Runnable action) {
        queue.add(new Event(now + delay, added++, action));
    }

    /** Runs until no action is left. */
    void run() {
        while (!queue.isEmpty()) {
            Event e = queue.poll();
            now = e.at();
            e.action().run();
        }
    }
}
