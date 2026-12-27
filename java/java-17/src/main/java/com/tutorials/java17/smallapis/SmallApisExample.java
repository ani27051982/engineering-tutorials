package com.tutorials.java17.smallapis;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Smaller API additions in Java 17 (all STANDARD), found by comparing the Java 16 and 17 API.
 *
 * <ul>
 *   <li>{@link Map.Entry#copyOf(Map.Entry)}: an unmodifiable, detached copy of a map entry (entries
 *       of a HashMap are views; keeping them after the map changes is a bug).</li>
 *   <li>{@link Process#inputReader()}, {@link Process#errorReader()}, {@link Process#outputWriter()}
 *       (and overloads taking a Charset): ready-made readers/writers instead of wrapping
 *       {@code getInputStream()} in an {@code InputStreamReader} yourself. Without an argument they
 *       use the {@code native.encoding} charset, i.e. what the child process most likely writes.</li>
 *   <li>{@link MethodHandles#tableSwitch(MethodHandle, MethodHandle...)}: a method handle that
 *       selects a target by an int index, a building block for language runtimes.</li>
 *   <li>Also new: {@code Console.charset()}, {@code ThreadLocalRandom.nextFloat(bound)},
 *       {@code ForkJoinPool.invokeAny/invokeAll} with timeouts, {@code DatagramSocket.joinGroup},
 *       {@code jdk.jfr.consumer.RecordingStream.dump(Path)}.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class SmallApisExample {

    private SmallApisExample() {
    }

    /**
     * Keeps a snapshot of an entry that survives later changes to the map.
     *
     * @param map  a mutable map
     * @param key  the key to snapshot
     * @return the detached copy of the entry
     */
    public static Map.Entry<String, Integer> snapshot(Map<String, Integer> map, String key) {
        for (Map.Entry<String, Integer> entry : map.entrySet()) {
            if (entry.getKey().equals(key)) {
                // The live entry would reflect later puts; copyOf freezes key and value.
                return Map.Entry.copyOf(entry);
            }
        }
        throw new IllegalArgumentException("no such key: " + key);
    }

    /**
     * Runs a command and returns its standard-output lines, read with {@link Process#inputReader()}.
     *
     * @param command program and arguments
     * @return stdout lines
     */
    public static List<String> stdoutLines(List<String> command) {
        try {
            // Nobody reads stderr here. Left as a pipe, a child that writes more than the pipe holds
            // (64 KB on Linux) would block, and this method would wait for ever.
            Process process = new ProcessBuilder(command)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try (BufferedReader out = process.inputReader()) {
                List<String> lines = out.lines().collect(Collectors.toList());
                process.waitFor();
                return lines;
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * Runs a command and returns its standard-error lines, read with {@link Process#errorReader()}.
     *
     * @param command program and arguments
     * @return stderr lines
     */
    public static List<String> stderrLines(List<String> command) {
        try {
            ProcessBuilder builder = new ProcessBuilder(command)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD); // nobody reads stdout here
            builder.environment().remove("JAVA_TOOL_OPTIONS"); // avoid "Picked up ..." noise from the JVM
            Process process = builder.start();
            try (BufferedReader err = process.errorReader()) {
                List<String> lines = err.lines().collect(Collectors.toList());
                process.waitFor();
                return lines;
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * Builds a "switch" from method handles: index 0 → "zero", 1 → "one", anything else → "many".
     *
     * @param index the selector
     * @return the selected label
     */
    public static String tableSwitch(int index) {
        try {
            // Every case handle must have the type (int)String: the selector comes first.
            MethodType type = MethodType.methodType(String.class, int.class);
            MethodHandle zero = MethodHandles.dropArguments(MethodHandles.constant(String.class, "zero"), 0, int.class);
            MethodHandle one = MethodHandles.dropArguments(MethodHandles.constant(String.class, "one"), 0, int.class);
            MethodHandle many = MethodHandles.dropArguments(MethodHandles.constant(String.class, "many"), 0, int.class);
            MethodHandle table = MethodHandles.tableSwitch(many, zero, one); // default first, then cases 0..n-1
            assert table.type().equals(type);
            return (String) table.invokeExact(index);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /**
     * Prints a deterministic walkthrough (process examples run in the integration tests only,
     * because their output depends on the installed JDK).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Smaller Java 17 APIs ==");
        Map<String, Integer> stock = new HashMap<>(Map.of("apples", 3));
        Map.Entry<String, Integer> frozen = snapshot(stock, "apples");
        stock.put("apples", 10);
        out.println("Map.Entry.copyOf snapshot after map changed = " + frozen + " (map now " + stock + ")");
        try {
            frozen.setValue(99);
        } catch (UnsupportedOperationException e) {
            out.println("copy.setValue(99) -> UnsupportedOperationException");
        }
        out.println("tableSwitch(0) = " + tableSwitch(0) + ", tableSwitch(1) = " + tableSwitch(1)
                + ", tableSwitch(7) = " + tableSwitch(7) + ", tableSwitch(-1) = " + tableSwitch(-1));
    }

    /**
     * Runs the demo on the console.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
