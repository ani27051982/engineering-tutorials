package com.tutorials.parking.sim;

import com.tutorials.parking.core.VirtualClock;
import java.util.PriorityQueue;

/**
 * A discrete-event loop on a virtual clock: events run in time order (ties in scheduling
 * order), and the clock jumps to each event's time. Nothing sleeps, so a three-hour morning
 * runs in well under a second, and the same seed gives the same history on every machine.
 *
 * @author Animesh Kumar Dubey
 */
public final class EventLoop {

    private record Ev(long at, long seq, Runnable action) implements Comparable<Ev> {
        @Override
        public int compareTo(Ev o) {
            int c = Long.compare(at, o.at);
            return c != 0 ? c : Long.compare(seq, o.seq);
        }
    }

    private final VirtualClock clock;
    private final PriorityQueue<Ev> queue = new PriorityQueue<>();
    private long seq;

    /**
     * @param clock the clock this loop moves
     */
    public EventLoop(VirtualClock clock) {
        this.clock = clock;
    }

    /**
     * @param atMicros virtual time
     * @param action   what happens then
     */
    public void at(long atMicros, Runnable action) {
        queue.add(new Ev(Math.max(atMicros, clock.micros()), seq++, action));
    }

    /**
     * @param delayMicros from now
     * @param action      what happens then
     */
    public void after(long delayMicros, Runnable action) {
        at(clock.micros() + delayMicros, action);
    }

    /** @return now in virtual microseconds */
    public long now() {
        return clock.micros();
    }

    /** Runs until no events are left. */
    public void run() {
        while (!queue.isEmpty()) {
            Ev e = queue.poll();
            clock.setMicros(e.at);
            e.action.run();
        }
    }
}
