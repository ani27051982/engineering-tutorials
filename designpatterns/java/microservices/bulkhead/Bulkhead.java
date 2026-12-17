package microservices.bulkhead;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Isolates one dependency in its own pool of concurrent calls: the Bulkhead pattern.
 *
 * <pre>
 * acquire(id) --slot free-------------------------&gt; ACTIVE   (runs now)
 *             --all slots busy, queue has room----&gt; QUEUED   (FIFO, waits)
 *             --all slots busy, queue full--------&gt; REJECTED (fail fast, counted)
 * release(id) --queue not empty--&gt; the OLDEST queued call becomes ACTIVE
 * </pre>
 *
 * <p>Invariant: the queue is only non-empty while every slot is taken, so a new call never
 * overtakes a waiting one. {@code acquire}/{@code release} model calls that span time (start now,
 * finish later), which keeps the queue visible in a deterministic lesson; {@link #execute(Supplier)}
 * is the wrapper for an ordinary synchronous call, which cannot wait and is rejected instead.
 * Behaviour matches {@code bulkhead.json}. All methods are {@code synchronized}.
 *
 * @author Animesh Kumar Dubey
 */
public final class Bulkhead {

    /** Prefix for the ids {@link #execute(Supplier)} uses; a NUL cannot clash with caller ids. */
    private static final String EXECUTE_ID_PREFIX = "\0execute-";

    private final String name;
    private final int maxConcurrent;
    private final int maxQueue;
    private final Set<String> active = new HashSet<>();
    private final Deque<String> queue = new ArrayDeque<>();
    private long rejected;
    private long nextExecuteId;

    /**
     * Creates an empty bulkhead.
     *
     * @param name the dependency this bulkhead protects
     * @param maxConcurrent slots, at least 1
     * @param maxQueue waiting calls allowed, not negative
     * @throws IllegalArgumentException for invalid limits
     */
    public Bulkhead(String name, int maxConcurrent, int maxQueue) {
        if (maxConcurrent < 1 || maxQueue < 0) {
            throw new IllegalArgumentException("maxConcurrent must be >= 1 and maxQueue >= 0");
        }
        this.name = name;
        this.maxConcurrent = maxConcurrent;
        this.maxQueue = maxQueue;
    }

    /**
     * The dependency's name.
     *
     * @return the name
     */
    public String name() {
        return name;
    }

    /**
     * Number of slots.
     *
     * @return maximum concurrent calls
     */
    public int maxConcurrent() {
        return maxConcurrent;
    }

    /**
     * Admits, queues or rejects a call.
     *
     * @param callId caller-chosen id of the call
     * @return what happened to the call
     * @throws IllegalArgumentException if {@code callId} is already active or queued
     */
    public synchronized Admission acquire(String callId) {
        if (active.contains(callId) || queue.contains(callId)) {
            throw new IllegalArgumentException("call '" + callId + "' is already in bulkhead '" + name + "'");
        }
        if (active.size() < maxConcurrent) {
            active.add(callId);
            return Admission.ACTIVE;
        }
        if (queue.size() < maxQueue) {
            queue.addLast(callId);
            return Admission.QUEUED;
        }
        rejected++;
        return Admission.REJECTED;
    }

    /**
     * Frees the slot of an active call and hands it to the oldest queued call, if any.
     *
     * @param callId id of an active call
     * @return the id of the call that now holds the slot, or empty when nobody was waiting
     * @throws IllegalArgumentException if {@code callId} is not active (unknown or only queued)
     */
    public synchronized Optional<String> release(String callId) {
        if (!active.remove(callId)) {
            throw new IllegalArgumentException("call '" + callId + "' is not active in bulkhead '" + name + "'");
        }
        // Hand the slot over directly instead of letting callers race for it: FIFO keeps it fair.
        String promoted = queue.pollFirst();
        if (promoted != null) {
            active.add(promoted);
        }
        return Optional.ofNullable(promoted);
    }

    /**
     * Runs the action in a free slot and always releases the slot afterwards.
     *
     * @param action the call to protect
     * @param <T> result type
     * @return the action's result
     * @throws BulkheadFullException if no slot is free (the action does not run)
     */
    public <T> T execute(Supplier<T> action) {
        String callId;
        synchronized (this) {
            // A free slot implies an empty queue, so taking it never overtakes a waiting call.
            if (active.size() >= maxConcurrent) {
                rejected++;
                throw new BulkheadFullException(name);
            }
            callId = EXECUTE_ID_PREFIX + (++nextExecuteId);
            active.add(callId);
        }
        try {
            return action.get();
        } finally {
            release(callId);
        }
    }

    /**
     * Calls holding a slot.
     *
     * @return active count
     */
    public synchronized int activeCount() {
        return active.size();
    }

    /**
     * Calls waiting for a slot.
     *
     * @return queued count
     */
    public synchronized int queuedCount() {
        return queue.size();
    }

    /**
     * Calls turned away since creation.
     *
     * @return rejected count
     */
    public synchronized long rejectedCount() {
        return rejected;
    }

    /**
     * Whether every slot is taken; a health check reports this.
     *
     * @return true when saturated
     */
    public synchronized boolean isSaturated() {
        return active.size() == maxConcurrent;
    }

    /**
     * Runnable demo of the Bulkhead lesson: each downstream gets its own small pool of slots and a
     * FIFO queue, so a slow payments service can fill its own bulkhead (active, queued, rejected)
     * while calls to the catalog still run. Shows release handing the slot to the oldest waiter,
     * the synchronous wrapper failing fast when full, and releasing an unknown call.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=microservices.bulkhead.Bulkhead}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Bulkhead ==");
        BulkheadRegistry registry = new BulkheadRegistry();
        Bulkhead payments = registry.register("payments", 1, 1);
        Bulkhead catalog = registry.register("catalog", 2, 0);
        System.out.println("registry -> " + registry.names() + " (payments: 1 slot + 1 queued, catalog: 2 slots)");
        // acquire/release model calls that start now and finish later.
        System.out.println("payments acquire(p1) -> " + payments.acquire("p1"));
        System.out.println("payments acquire(p2) -> " + payments.acquire("p2"));
        System.out.println("payments acquire(p3) -> " + payments.acquire("p3") + ", saturated=" + payments.isSaturated()
                + ", rejected=" + payments.rejectedCount());
        // Isolation: payments being full does not touch the catalog's slots.
        System.out.println("catalog execute(page) while payments is full -> " + catalog.execute(() -> "page sku-1")
                + ", catalog active after=" + catalog.activeCount());
        System.out.println("payments release(p1) -> " + payments.release("p1") + " takes the slot; active="
                + payments.activeCount() + ", queued=" + payments.queuedCount());
        try {
            payments.execute(() -> "charge");
        } catch (BulkheadFullException e) {
            System.out.println("payments execute(charge) with no free slot -> error: " + e.getMessage()
                    + " (HTTP " + e.httpStatus() + ")");
        }
        try {
            catalog.execute(() -> {
                throw new IllegalStateException("catalog 500");
            });
        } catch (IllegalStateException e) {
            // The wrapper releases the slot in finally, so a failing call cannot leak capacity.
            System.out.println("catalog execute(failing call) -> error: " + e.getMessage() + ", active after="
                    + catalog.activeCount());
        }
        try {
            payments.release("p9");
        } catch (IllegalArgumentException e) {
            System.out.println("payments release(p9) -> error: " + e.getMessage());
        }
    }
}
