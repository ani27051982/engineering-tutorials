// Author: Animesh Kumar Dubey
package com.tutorials.tickets.core;

import java.util.Arrays;

/**
 * A discrete-event scheduler: the virtual clock the simulations and worked examples run
 * on.
 *
 * <p>Time is a {@code long} of microseconds. Tasks run in time order, and tasks due at the
 * same microsecond run in the order they were scheduled, so a run is a pure function of
 * its inputs and its random seed. The simulations and the tests advance this clock as fast
 * as the CPU allows. The components they drive (hold service, waiting room, rate limiter,
 * load shedder, booking saga) take the time as an argument, so the HTTP server runs the
 * same code on the wall clock.
 *
 * <p>Not thread-safe: one simulation owns one scheduler.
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

    // A 4-ary heap ordered by (at, seq), kept in parallel arrays so that a million pending
    // tasks stay cheap: the comparisons read two long arrays, not scattered objects.
    private long[] heapAt = new long[1024];
    private long[] heapSeq = new long[1024];
    private Timer[] heap = new Timer[1024];
    private int size;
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
        push(t);
        return t;
    }

    /**
     * Runs the next pending task, moving the clock to its time.
     *
     * @return false when nothing is pending
     */
    public boolean runNext() {
        while (size > 0) {
            Timer t = pop();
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
        while (true) {
            long next = nextTime();
            if (next == Long.MAX_VALUE || next > time) {
                break;
            }
            runNext();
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
        while (size > 0 && heap[0].cancelled) {
            pop();
        }
        return size == 0 ? Long.MAX_VALUE : heap[0].at;
    }

    private void push(Timer t) {
        if (size == heap.length) {
            heap = Arrays.copyOf(heap, size * 2);
            heapAt = Arrays.copyOf(heapAt, size * 2);
            heapSeq = Arrays.copyOf(heapSeq, size * 2);
        }
        int i = size++;
        long at = t.at;
        long sq = t.seq;
        while (i > 0) {
            int parent = (i - 1) >>> 2;
            long pa = heapAt[parent];
            if (pa < at || (pa == at && heapSeq[parent] < sq)) {
                break;
            }
            move(parent, i);
            i = parent;
        }
        heap[i] = t;
        heapAt[i] = at;
        heapSeq[i] = sq;
    }

    private Timer pop() {
        Timer top = heap[0];
        int last = --size;
        Timer t = heap[last];
        long at = heapAt[last];
        long sq = heapSeq[last];
        heap[last] = null;
        if (size > 0) {
            int i = 0;
            while (true) {
                int first = 4 * i + 1;
                if (first >= size) {
                    break;
                }
                int best = first;
                int end = Math.min(first + 4, size);
                for (int c = first + 1; c < end; c++) {
                    if (heapAt[c] < heapAt[best] || (heapAt[c] == heapAt[best] && heapSeq[c] < heapSeq[best])) {
                        best = c;
                    }
                }
                if (at < heapAt[best] || (at == heapAt[best] && sq < heapSeq[best])) {
                    break;
                }
                move(best, i);
                i = best;
            }
            heap[i] = t;
            heapAt[i] = at;
            heapSeq[i] = sq;
        }
        return top;
    }

    private void move(int from, int to) {
        heap[to] = heap[from];
        heapAt[to] = heapAt[from];
        heapSeq[to] = heapSeq[from];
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
