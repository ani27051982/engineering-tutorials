package com.tutorials.java18.finalization;

import java.io.PrintStream;
import java.lang.ref.Cleaner;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * JEP 421 (Standard in Java 18): finalization is deprecated for removal; use try-with-resources
 * and {@link Cleaner} instead.
 *
 * <p>Overriding {@code Object.finalize()} to release resources has been a known trap since
 * Java 1.0: it may run late or never, it runs on an unspecified thread, it can resurrect the
 * object, and every finalizable object makes garbage collection slower. Java 9 deprecated it;
 * Java 18 marks {@code Object.finalize()}, {@code Runtime.runFinalization()} and
 * {@code System.runFinalization()} {@code @Deprecated(forRemoval = true)} and adds the launcher
 * option {@code --finalization=disabled} so you can test whether your application (and its
 * libraries) still relies on finalizers. JFR also gained a {@code jdk.FinalizerStatistics} event.
 *
 * <p>The replacement has two layers, both shown here:
 * <ol>
 *   <li><b>Explicit release</b>: implement {@link AutoCloseable} and use try-with-resources.
 *       This is the normal path and it is deterministic.</li>
 *   <li><b>Safety net</b>: register a cleaning action with a {@link Cleaner}. It runs at most
 *       once, either when {@code close()} calls {@link Cleaner.Cleanable#clean()} or, if the
 *       caller forgot, some time after the object became unreachable. The action must not
 *       refer to the object itself (otherwise it never becomes unreachable), which is why the
 *       state lives in a separate static nested class.</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
public final class CleanerInsteadOfFinalize {

    /** One shared Cleaner: each Cleaner owns a daemon thread, so do not create one per object. */
    private static final Cleaner CLEANER = Cleaner.create();

    /** Log of released handles, so the demo and the tests can see exactly what was cleaned. */
    private static final List<String> RELEASED = Collections.synchronizedList(new ArrayList<>());

    /** Counts how often any cleaning action ran (to prove "at most once"). */
    private static final AtomicInteger CLEAN_RUNS = new AtomicInteger();

    private CleanerInsteadOfFinalize() {
    }

    /**
     * The state the cleaning action needs. It is a static nested class and holds only the
     * handle name, never a reference to the owning {@link NativeBuffer}.
     */
    private static final class State implements Runnable {
        private final String handle;

        State(String handle) {
            this.handle = handle;
        }

        /** The clean-up action: releases the pretend native handle (at most once). */
        @Override
        public void run() {
            // Runs once: either from close() or from the Cleaner thread after GC.
            CLEAN_RUNS.incrementAndGet();
            RELEASED.add(handle);
        }
    }

    /** A resource that pretends to hold native memory; the modern replacement for a finalizer. */
    public static final class NativeBuffer implements AutoCloseable {
        private final Cleaner.Cleanable cleanable;
        private final String handle;
        private boolean closed;

        /** "Allocates" the resource and registers the safety-net cleaning action. */
        public NativeBuffer(String handle) {
            this.handle = handle;
            this.cleanable = CLEANER.register(this, new State(handle));
        }

        /** Uses the resource; fails after close, as a real native handle would. */
        public String read() {
            if (closed) {
                throw new IllegalStateException(handle + " is closed");
            }
            return "data from " + handle;
        }

        /** Releases now; calling it again is harmless because clean() runs the action only once. */
        @Override
        public void close() {
            closed = true;
            cleanable.clean();
        }
    }

    /** Handles released so far, in release order. */
    public static List<String> released() {
        synchronized (RELEASED) {
            return List.copyOf(RELEASED);
        }
    }

    /** How many times any cleaning action has run. */
    public static int cleanRuns() {
        return CLEAN_RUNS.get();
    }

    /** Clears the log (tests call this so they do not see each other's handles). */
    public static void resetLog() {
        RELEASED.clear();
        CLEAN_RUNS.set(0);
    }

    /** True if {@code Object.finalize()} carries {@code @Deprecated(forRemoval = true)} (Java 18+). */
    public static boolean finalizeIsDeprecatedForRemoval() {
        try {
            Method finalize = Object.class.getDeclaredMethod("finalize");
            Deprecated deprecated = finalize.getAnnotation(Deprecated.class);
            return deprecated != null && deprecated.forRemoval();
        } catch (NoSuchMethodException e) {
            // A future JDK without finalize() at all would also count as "on the way out".
            return true;
        }
    }

    /** Prints the walkthrough (only deterministic, explicit clean-ups; GC timing is never printed). */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 18, JEP 421] finalization deprecated for removal -> use Cleaner");
        resetLog();
        out.println("Object.finalize() @Deprecated(forRemoval=true) = " + finalizeIsDeprecatedForRemoval());
        try (NativeBuffer a = new NativeBuffer("buffer-A"); NativeBuffer b = new NativeBuffer("buffer-B")) {
            out.println(a.read());
            out.println(b.read());
        }
        // try-with-resources closes in reverse order of declaration: B first, then A.
        out.println("released after try-with-resources: " + released());
        NativeBuffer c = new NativeBuffer("buffer-C");
        c.close();
        c.close();
        out.println("closing buffer-C twice runs the action " + (cleanRuns() - 2) + " time(s)");
        try {
            c.read();
        } catch (IllegalStateException e) {
            out.println("read after close -> IllegalStateException: " + e.getMessage());
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
