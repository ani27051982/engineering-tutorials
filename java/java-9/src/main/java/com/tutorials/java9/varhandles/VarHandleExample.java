package com.tutorials.java9.varhandles;

import java.io.PrintStream;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Variable handles (JEP 193 "Variable Handles", Standard in Java 9) and spin-wait hints
 * (JEP 285, {@code Thread.onSpinWait()}).
 *
 * <p>A {@link VarHandle} is a typed reference to a field, a static field or an array element that
 * supports atomic and memory-ordered access: {@code compareAndSet}, {@code getAndAdd},
 * {@code getAcquire}/{@code setRelease}, {@code getVolatile}/{@code setVolatile},
 * {@code getOpaque}... <strong>Problem solved:</strong> before Java 9 the only way to do a CAS on a
 * plain field was {@code AtomicXxxFieldUpdater} (reflection-based, slower) or the unsupported
 * {@code sun.misc.Unsafe}. VarHandles are the safe, fast, public replacement; the JDK's own
 * concurrency classes were rewritten on top of them.
 *
 * <p>Obtain one with {@code MethodHandles.lookup().findVarHandle(Owner.class, "field", type)}
 * (the lookup checks access rights once) or {@code MethodHandles.arrayElementVarHandle(int[].class)}.
 * Store it in a {@code static final} field so the JIT can optimise it.
 *
 * <p>Most application code should still use {@code AtomicInteger} and friends; VarHandles matter
 * when you write lock-free data structures or want to avoid one extra object per field.
 *
 * @author Animesh Kumar Dubey
 */
public final class VarHandleExample {

    private VarHandleExample() {
    }

    /** A counter with a plain volatile int field, updated atomically through a VarHandle. */
    public static final class Counter {
        /** The handle, resolved once. */
        private static final VarHandle COUNT;

        static {
            try {
                COUNT = MethodHandles.lookup().findVarHandle(Counter.class, "count", int.class);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        @SuppressWarnings("unused") // accessed through the VarHandle
        private volatile int count;

        /**
         * Atomically increments, like AtomicInteger.getAndIncrement, without an AtomicInteger object.
         *
         * @return the previous value
         */
        public int getAndIncrement() {
            return (int) COUNT.getAndAdd(this, 1);
        }

        /**
         * Compare-and-set.
         *
         * @param expected expected current value
         * @param newValue value to set if it matches
         * @return true if the value was updated
         */
        public boolean compareAndSet(int expected, int newValue) {
            return COUNT.compareAndSet(this, expected, newValue);
        }

        /**
         * Volatile read through the handle.
         *
         * @return the current value
         */
        public int get() {
            return (int) COUNT.getVolatile(this);
        }
    }

    /**
     * Increments a Counter from several threads.
     *
     * @param threads number of threads
     * @param perThread increments each
     * @return the final count (always threads * perThread)
     * @throws InterruptedException if interrupted
     */
    public static int concurrentIncrements(int threads, int perThread) throws InterruptedException {
        Counter c = new Counter();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (int t = 0; t < threads; t++) {
            pool.execute(() -> {
                for (int i = 0; i < perThread; i++) {
                    c.getAndIncrement();
                }
            });
        }
        pool.shutdown();
        if (!pool.awaitTermination(30, TimeUnit.SECONDS)) {
            throw new IllegalStateException("workers did not finish");
        }
        return c.get();
    }

    /**
     * Array element VarHandle: atomic operations on individual array slots.
     *
     * @return the array after a CAS that succeeds and one that fails
     */
    public static String arrayElements() {
        VarHandle slots = MethodHandles.arrayElementVarHandle(int[].class);
        int[] data = {10, 20, 30};
        boolean first = slots.compareAndSet(data, 1, 20, 21);   // slot 1 is 20: succeeds
        boolean second = slots.compareAndSet(data, 2, 99, 100); // slot 2 is not 99: fails
        int old = (int) slots.getAndAdd(data, 0, 5);
        return "cas(1,20->21)=" + first + ", cas(2,99->100)=" + second + ", getAndAdd(0,+5) returned " + old
                + ", array=" + java.util.Arrays.toString(data);
    }

    /**
     * Release/acquire publication: a writer sets data with plain writes, then a flag with
     * setRelease; a reader that sees the flag via getAcquire is guaranteed to see the data.
     * Thread.onSpinWait() (JEP 285) tells the CPU we are busy-waiting.
     *
     * @return the value the reader observed
     * @throws InterruptedException if interrupted
     */
    public static int releaseAcquirePublication() throws InterruptedException {
        Mailbox box = new Mailbox();
        Thread writer = new Thread(() -> box.publish(42));
        writer.start();
        int value = box.awaitValue();
        writer.join();
        return value;
    }

    /** Holder for the release/acquire example. */
    static final class Mailbox {
        private static final VarHandle READY;

        static {
            try {
                READY = MethodHandles.lookup().findVarHandle(Mailbox.class, "ready", boolean.class);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private int payload;          // plain field
        @SuppressWarnings("unused")
        private boolean ready;        // accessed only via READY

        void publish(int value) {
            payload = value;           // 1. plain write
            READY.setRelease(this, true); // 2. release: (1) cannot be reordered after this
        }

        int awaitValue() {
            while (!(boolean) READY.getAcquire(this)) { // acquire: later reads cannot move before this
                Thread.onSpinWait(); // JEP 285: a hint for the processor (PAUSE on x86)
            }
            return payload;
        }
    }

    /**
     * The handle reports its shape.
     *
     * @return the variable type and coordinate types of Counter.count's handle
     */
    public static String describeHandle() {
        VarHandle h = Counter.COUNT;
        return "varType=" + h.varType().getSimpleName() + ", coordinates=" + h.coordinateTypes().stream()
                .map(Class::getSimpleName).collect(java.util.stream.Collectors.toList())
                + ", supports CAS: " + h.isAccessModeSupported(VarHandle.AccessMode.COMPARE_AND_SET);
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== VarHandles (JEP 193) and Thread.onSpinWait (JEP 285), Standard in Java 9 ==");
        try {
            out.println("4 threads x 25000 getAndAdd = " + concurrentIncrements(4, 25_000));
            out.println("release/acquire publication saw " + releaseAcquirePublication());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.println("interrupted");
        }
        Counter c = new Counter();
        out.println("compareAndSet(0, 5)=" + c.compareAndSet(0, 5) + ", compareAndSet(0, 6)=" + c.compareAndSet(0, 6)
                + ", value=" + c.get());
        out.println(arrayElements());
        out.println(describeHandle());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
