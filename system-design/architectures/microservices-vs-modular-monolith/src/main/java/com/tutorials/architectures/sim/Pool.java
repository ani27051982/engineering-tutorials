package com.tutorials.architectures.sim;

import java.util.ArrayDeque;

/**
 * A counted resource with a FIFO wait queue: the cores of a process, its worker threads, its
 * database connections, a database's cores, a bulkhead's permits. It also integrates how
 * busy it was over time, for utilization and the autoscaler.
 *
 * @author Animesh Kumar Dubey
 */
public final class Pool {

    private final Engine engine;
    private final int capacity;
    private final int maxQueue;
    private final ArrayDeque<Runnable> waiting = new ArrayDeque<>();
    private int inUse;
    private long busyArea;
    private long lastChange;
    private long rejected;

    /**
     * Creates a pool.
     *
     * @param engine   the scheduler
     * @param capacity units
     * @param maxQueue how many may wait; more are rejected (Integer.MAX_VALUE: unbounded)
     */
    public Pool(Engine engine, int capacity, int maxQueue) {
        this.engine = engine;
        this.capacity = capacity;
        this.maxQueue = maxQueue;
        this.lastChange = engine.now();
    }

    private void mark() {
        long t = engine.now();
        busyArea += (long) inUse * (t - lastChange);
        lastChange = t;
    }

    /**
     * Takes one unit now, or waits for one.
     *
     * @param granted runs when the unit is held
     * @return false if refused (the queue is full or the pool has no units at all)
     */
    public boolean acquire(Runnable granted) {
        if (capacity == 0) {
            rejected++;
            return false;
        }
        if (inUse < capacity) {
            mark();
            inUse++;
            granted.run();
            return true;
        }
        if (waiting.size() >= maxQueue) {
            rejected++;
            return false;
        }
        waiting.add(granted);
        return true;
    }

    /**
     * Takes one unit only if one is free right now (a bulkhead: fail fast instead of waiting).
     *
     * @return true if taken
     */
    public boolean tryAcquire() {
        if (inUse < capacity) {
            mark();
            inUse++;
            return true;
        }
        rejected++;
        return false;
    }

    /** Gives one unit back; the next waiter (if any) gets it in a fresh event. */
    public void release() {
        Runnable next = waiting.poll();
        if (next != null) {
            engine.after(0, next); // the unit passes straight to the waiter
            return;
        }
        mark();
        inUse--;
    }

    /** @return units held */
    public int inUse() {
        return inUse;
    }

    /** @return waiters */
    public int queued() {
        return waiting.size();
    }

    /** @return capacity */
    public int capacity() {
        return capacity;
    }

    /** @return refusals so far */
    public long rejected() {
        return rejected;
    }

    /** @return unit-microseconds held so far (up to now) */
    public long busyArea() {
        mark();
        return busyArea;
    }
}
