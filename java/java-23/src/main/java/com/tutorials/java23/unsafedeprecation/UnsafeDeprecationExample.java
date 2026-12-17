package com.tutorials.java23.unsafedeprecation;

import java.io.PrintStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Deprecate the memory-access methods in {@code sun.misc.Unsafe} for removal (JEP 471, Java 23):
 * {@code getInt}, {@code putLong}, {@code compareAndSwapInt}, {@code allocateMemory} and friends
 * are now {@code @Deprecated(forRemoval = true, since = "23")}.
 *
 * <p>{@code sun.misc.Unsafe} was never a supported API, but libraries (Netty, Agrona, serializers,
 * caches) used it for two things the language lacked: atomic field access and off-heap memory.
 * Both now have safe, supported replacements, so the unsafe versions are on their way out:
 * <ul>
 *   <li>on-heap: {@link VarHandle} (Java 9) for atomic/volatile/plain access to fields and array
 *       elements: {@code compareAndSet}, {@code getAndAdd}, {@code getVolatile}, ...;</li>
 *   <li>off-heap: the Foreign Function &amp; Memory API (Java 22): {@link Arena} and
 *       {@link MemorySegment}, bounds-checked and freed deterministically.</li>
 * </ul>
 * Java 23 also adds the launcher option {@code --sun-misc-unsafe-memory-access=allow|warn|debug|deny}
 * to find (or block) remaining uses; the default is {@code allow} in 23 and became {@code warn} in 24.
 *
 * <p>This class does not call {@code Unsafe}; it reads the deprecation annotations reflectively
 * (they have run-time retention) and shows the replacement for each use.
 *
 * @author Animesh Kumar Dubey
 */
public final class UnsafeDeprecationExample {

    /** A counter field updated atomically through a VarHandle instead of Unsafe.compareAndSwapInt. */
    private volatile int counter;

    /** Handle for {@link #counter}: found once, then used like a typed, safe field pointer. */
    private static final VarHandle COUNTER;

    /** Handle for elements of {@code long[]}: replaces Unsafe.getLongVolatile(array, offset). */
    private static final VarHandle LONG_ARRAY = MethodHandles.arrayElementVarHandle(long[].class);

    static {
        try {
            COUNTER = MethodHandles.lookup().findVarHandle(UnsafeDeprecationExample.class, "counter", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private UnsafeDeprecationExample() {
    }

    /**
     * Reports how one {@code sun.misc.Unsafe} method is deprecated.
     *
     * @param name method name
     * @param parameterTypes its parameter types
     * @return e.g. "getInt: forRemoval=true since=23", or "getInt: not deprecated"
     * @throws ReflectiveOperationException if Unsafe or the method cannot be found
     */
    public static String deprecationOf(String name, Class<?>... parameterTypes) throws ReflectiveOperationException {
        // sun.misc.Unsafe lives in module jdk.unsupported, which exports sun.misc to everyone,
        // so looking up its public methods needs no special flags.
        Method method = Class.forName("sun.misc.Unsafe").getMethod(name, parameterTypes);
        Deprecated deprecated = method.getAnnotation(Deprecated.class);
        if (deprecated == null) {
            return name + ": not deprecated";
        }
        return name + ": forRemoval=" + deprecated.forRemoval() + " since=" + deprecated.since();
    }

    /**
     * Atomically increments a field {@code times} times from {@code threads} threads using
     * {@link VarHandle#getAndAdd}: the supported replacement for {@code Unsafe.getAndAddInt}.
     *
     * @param threads number of threads
     * @param times increments per thread
     * @return the final value (threads * times)
     * @throws InterruptedException if interrupted while joining
     */
    public static int atomicIncrements(int threads, int times) throws InterruptedException {
        UnsafeDeprecationExample holder = new UnsafeDeprecationExample();
        Thread[] workers = new Thread[threads];
        for (int t = 0; t < threads; t++) {
            workers[t] = Thread.ofVirtual().start(() -> {
                for (int i = 0; i < times; i++) {
                    COUNTER.getAndAdd(holder, 1);
                }
            });
        }
        for (Thread worker : workers) {
            worker.join();
        }
        return (int) COUNTER.getVolatile(holder);
    }

    /**
     * Compare-and-set on an array element: replaces {@code Unsafe.compareAndSwapLong(array, offset, ...)}.
     *
     * @return "[1, 99, 3] swapped=true second=false"
     */
    public static String arrayCompareAndSet() {
        long[] values = {1, 2, 3};
        boolean first = LONG_ARRAY.compareAndSet(values, 1, 2L, 99L);  // index instead of raw offset
        boolean second = LONG_ARRAY.compareAndSet(values, 1, 2L, 77L);  // fails: value is 99 now
        return java.util.Arrays.toString(values) + " swapped=" + first + " second=" + second;
    }

    /**
     * Off-heap memory with FFM: replaces {@code Unsafe.allocateMemory/putLong/getLong/freeMemory}.
     *
     * @param values values to store off-heap
     * @return their sum read back
     */
    public static long offHeapSum(long... values) {
        try (Arena arena = Arena.ofConfined()) {             // freeMemory happens at close
            MemorySegment memory = arena.allocate(ValueLayout.JAVA_LONG, values.length);
            for (int i = 0; i < values.length; i++) {
                memory.setAtIndex(ValueLayout.JAVA_LONG, i, values[i]); // bounds-checked putLong
            }
            long sum = 0;
            for (int i = 0; i < values.length; i++) {
                sum += memory.getAtIndex(ValueLayout.JAVA_LONG, i);
            }
            return sum;
        }
    }

    /**
     * The values accepted by the new launcher option.
     *
     * @return allow, warn, debug, deny
     */
    public static List<String> launcherOptionValues() {
        return List.of("allow", "warn", "debug", "deny");
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Deprecate sun.misc.Unsafe memory-access methods (Java 23, JEP 471) ==");
        try {
            out.println(deprecationOf("getInt", Object.class, long.class));
            out.println(deprecationOf("compareAndSwapInt", Object.class, long.class, int.class, int.class));
            out.println(deprecationOf("allocateMemory", long.class));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        try {
            out.println("VarHandle.getAndAdd from 4 threads x 1000 = " + atomicIncrements(4, 1000));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        out.println("VarHandle array CAS: " + arrayCompareAndSet());
        out.println("FFM off-heap sum(10, 20, 30) = " + offHeapSum(10, 20, 30));
        out.println("--sun-misc-unsafe-memory-access=" + String.join("|", launcherOptionValues()));
    }

    /**
     * Really calls a deprecated {@code Unsafe} memory-access method, so that a child JVM started
     * with {@code --sun-misc-unsafe-memory-access=...} can show what each mode does.
     *
     * <p>Everything goes through reflection on purpose: {@code sun.misc.Unsafe} is not part of the
     * Java SE API, and calling it directly would make javac print "internal proprietary API" and
     * "deprecated for removal" warnings in this tutorial's build. Reflection still goes through
     * the real method, so the run-time check of JEP 471 applies.
     *
     * @return "allocateMemory/putLong/getLong/freeMemory ok: 42" when the calls were allowed
     * @throws ReflectiveOperationException if the reflective lookup fails; with
     *     {@code =deny} the cause is an {@link UnsupportedOperationException}
     */
    public static String callUnsafeMemoryAccess() throws ReflectiveOperationException {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        // The singleton lives in a private static field; jdk.unsupported opens sun.misc for this.
        java.lang.reflect.Field field = unsafeClass.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        Object unsafe = field.get(null);
        Method allocate = unsafeClass.getMethod("allocateMemory", long.class);
        Method putLong = unsafeClass.getMethod("putLong", long.class, long.class);
        Method getLong = unsafeClass.getMethod("getLong", long.class);
        Method free = unsafeClass.getMethod("freeMemory", long.class);
        long address = (long) allocate.invoke(unsafe, 8L);  // raw malloc: no bounds, no owner
        try {
            putLong.invoke(unsafe, address, 42L);
            return "allocateMemory/putLong/getLong/freeMemory ok: " + getLong.invoke(unsafe, address);
        } finally {
            free.invoke(unsafe, address);                   // forget this and the memory leaks
        }
    }

    /**
     * Runs the demo on the console. With {@code --probe} it instead calls the deprecated methods
     * for real (see {@link #callUnsafeMemoryAccess()}) and prints the outcome; the integration test
     * launches it that way under each {@code --sun-misc-unsafe-memory-access} mode.
     *
     * @param args empty for the demo, or {@code --probe}
     */
    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("--probe")) {
            try {
                System.out.println(callUnsafeMemoryAccess());
            } catch (java.lang.reflect.InvocationTargetException e) {
                // "deny" makes the Unsafe method itself throw; reflection wraps that exception.
                System.out.println("denied: " + e.getCause().getClass().getSimpleName());
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
            return;
        }
        demo(System.out);
    }
}
