package com.tutorials.saga.core;

import java.util.PriorityQueue;

/**
 * A discrete-event scheduler: the one clock every part of the saga system runs on, one task
 * at a time.
 *
 * <p>Time is a {@code long} of microseconds. Tasks run in time order, and tasks due at the
 * same microsecond run in the order they were scheduled, so a run is a pure function of
 * its inputs and its random seed. The simulation and the tests advance this clock as fast
 * as the CPU allows (a virtual clock); the HTTP server's {@link com.tutorials.saga.system.RealTimeDriver}
 * advances it in step with the wall clock. The saga code cannot tell the difference.
 *
 * <p>Not thread-safe: callers hold one lock around every use (the server does).
 *
 * @author Animesh Kumar Dubey
 */
public final class Scheduler {

    /** A scheduled task that can be cancelled before it runs. */
    public static final class Timer {
        private final long at;
        private final long seq;
        private final Runnable task;
        private boolean cancelled;
        private boolean done;

        private Timer(long at, long seq, Runnable task) {
            this.at = at;
            this.seq = seq;
            this.task = task;
        }

        /** Cancels the task if it has not run yet. */
        public void cancel() {
            cancelled = true;
        }

        /** @return true until the task runs or is cancelled */
        public boolean pending() {
            return !cancelled && !done;
        }

        /** @return when the task is due, in microseconds */
        public long at() {
            return at;
        }
    }

    private final PriorityQueue<Timer> queue = new PriorityQueue<>((a, b) ->
            a.at != b.at ? Long.compare(a.at, b.at) : Long.compare(a.seq, b.seq));
    private long now;
    private long seq;
    private long executed;

    /** @return the current time in microseconds */
    public long now() {
        return now;
    }

    /**
     * Schedules a task.
     *
     * @param delayMicros delay from now; negative counts as 0
     * @param task        what to run
     * @return a handle to cancel it
     */
    public Timer schedule(long delayMicros, Runnable task) {
        return at(now + Math.max(0, delayMicros), task);
    }

    /**
     * Schedules a task at an absolute time (not before now).
     *
     * @param time microseconds
     * @param task what to run
     * @return a handle to cancel it
     */
    public Timer at(long time, Runnable task) {
        Timer t = new Timer(Math.max(time, now), seq++, task);
        queue.add(t);
        return t;
    }

    /**
     * Runs the next pending task, moving the clock to its time.
     *
     * @return false when nothing is pending
     */
    public boolean runNext() {
        while (!queue.isEmpty()) {
            Timer t = queue.poll();
            if (t.cancelled) {
                continue;
            }
            now = t.at;
            t.done = true;
            executed++;
            t.task.run();
            return true;
        }
        return false;
    }

    /**
     * Runs every task due up to {@code time}, then sets the clock to {@code time}.
     *
     * @param time microseconds
     */
    public void runUntil(long time) {
        // nextTime() drops cancelled tasks first. Looking at the head of the queue alone would
        // let a cancelled task that is due pull in the next live one, however far in the future.
        while (nextTime() <= time && runNext()) {
            // runNext() did the work
        }
        now = Math.max(now, time);
    }

    /**
     * Runs tasks for a duration of virtual time.
     *
     * @param micros how long
     */
    public void runFor(long micros) {
        runUntil(now + micros);
    }

    /** @return the time of the next pending task, or {@link Long#MAX_VALUE} */
    public long nextTime() {
        while (!queue.isEmpty() && queue.peek().cancelled) {
            queue.poll();
        }
        return queue.isEmpty() ? Long.MAX_VALUE : queue.peek().at;
    }

    /** @return tasks run so far */
    public long executed() {
        return executed;
    }

    /**
     * Milliseconds to microseconds.
     *
     * @param ms milliseconds
     * @return microseconds
     */
    public static long ms(double ms) {
        return Math.round(ms * 1000);
    }
}
