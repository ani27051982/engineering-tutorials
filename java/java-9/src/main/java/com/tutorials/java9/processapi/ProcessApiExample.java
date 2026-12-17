package com.tutorials.java9.processapi;

import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Process API updates (JEP 102, Standard in Java 9): {@link ProcessHandle} and
 * {@link ProcessHandle.Info}.
 *
 * <p><strong>Problem solved:</strong> Java 8 could start a process but could not ask for its own
 * PID (people parsed {@code ManagementFactory.getRuntimeMXBean().getName()}), list child or
 * descendant processes, read a process's command line or start time, or get a callback when it
 * exits. Java 9 adds:
 * <ul>
 *   <li>{@code ProcessHandle.current()}, {@code pid()}, {@code ProcessHandle.of(pid)},
 *       {@code allProcesses()};</li>
 *   <li>{@code children()} and {@code descendants()};</li>
 *   <li>{@code info()}: command, arguments, start instant, CPU time, user (each Optional, because the
 *       OS may not tell);</li>
 *   <li>{@code onExit()}: a {@link CompletableFuture} completed when the process ends;</li>
 *   <li>{@code destroy()}/{@code destroyForcibly()}, and {@code Process.toHandle()}.</li>
 * </ul>
 * PIDs, times and users differ on every run, so the demo prints only facts that are stable
 * (comparisons and booleans), never the values themselves.
 *
 * @author Animesh Kumar Dubey
 */
public final class ProcessApiExample {

    private ProcessApiExample() {
    }

    /**
     * Path of the java launcher of the running JDK, so child processes use the same version.
     *
     * @return java.home/bin/java
     */
    public static String javaLauncher() {
        return System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
    }

    /**
     * Facts about the current process.
     *
     * @return stable, printable facts
     */
    public static String currentProcessFacts() {
        ProcessHandle me = ProcessHandle.current();
        ProcessHandle.Info info = me.info();
        boolean commandIsJava = info.command().map(c -> c.contains("java")).orElse(true); // empty = OS did not say
        return "pid > 0: " + (me.pid() > 0)
                + ", isAlive: " + me.isAlive()
                + ", same as ProcessHandle.of(pid): " + ProcessHandle.of(me.pid()).map(me::equals).orElse(false)
                + ", command looks like java: " + commandIsJava;
    }

    /**
     * Starts a short-lived child JVM ({@code java -version}) and waits for it with onExit().
     *
     * @return what was observed about the child
     * @throws IOException if the child cannot be started
     */
    public static String childProcessFacts() throws IOException {
        Process child = new ProcessBuilder(javaLauncher(), "-version")
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD) // Redirect.DISCARD is new in Java 9 too
                .start();
        ProcessHandle handle = child.toHandle();
        // onExit returns a CompletableFuture; join waits without polling.
        CompletableFuture<Process> exited = child.onExit();
        Process done = exited.orTimeout(60, TimeUnit.SECONDS).join();
        return "child pid != our pid: " + (handle.pid() != ProcessHandle.current().pid())
                + ", exit code via onExit: " + done.exitValue()
                + ", alive after exit: " + handle.isAlive();
    }

    /**
     * Starts a long-running child, finds it among our children, then destroys it and observes
     * the exit through onExit.
     *
     * @return what was observed
     * @throws IOException if the child cannot be started
     */
    public static String destroyChild() throws IOException {
        // A JVM that sleeps for a minute: this very class has a main that waits when given "sleep".
        Process child = new ProcessBuilder(javaLauncher(), "-cp", System.getProperty("java.class.path"),
                ProcessApiExample.class.getName(), "sleep")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        ProcessHandle h = child.toHandle();
        boolean listedAsChild = ProcessHandle.current().children().anyMatch(h::equals);
        boolean parentIsUs = h.parent().map(ProcessHandle.current()::equals).orElse(false);
        h.destroy(); // polite termination request (SIGTERM on Unix)
        ProcessHandle ended = h.onExit().orTimeout(60, TimeUnit.SECONDS).join();
        return "listed in children(): " + listedAsChild + ", parent() is us: " + parentIsUs
                + ", ended after destroy(): " + !ended.isAlive();
    }

    /**
     * Optional-valued info: the start instant should not be in the future.
     *
     * @return true if the OS reported a start time that is before now, or reported none
     */
    public static boolean startTimeIsInThePast() {
        Optional<java.time.Instant> start = ProcessHandle.current().info().startInstant();
        return start.map(s -> !s.isAfter(java.time.Instant.now())).orElse(true);
    }

    /** Prints the walkthrough; deterministic (only booleans and exit codes are printed). */
    public static void demo(PrintStream out) {
        out.println("== Process API (JEP 102, Standard in Java 9) ==");
        out.println(currentProcessFacts());
        out.println("start instant not in the future: " + startTimeIsInThePast());
        try {
            out.println(childProcessFacts());
            out.println("sleeping child: " + destroyChild());
        } catch (IOException e) {
            out.println("could not start child: " + e.getMessage());
        }
        List<String> sample = List.of("allProcesses()", "descendants()", "info().arguments()", "destroyForcibly()");
        out.println("also available: " + sample);
    }

    /**
     * Runs the demo, or sleeps for 60 seconds when called with "sleep" (used as a child process).
     *
     * @param args empty, or "sleep"
     * @throws InterruptedException if the sleep is interrupted
     */
    public static void main(String[] args) throws InterruptedException {
        if (args.length == 1 && args[0].equals("sleep")) {
            Thread.sleep(60_000);
            return;
        }
        demo(System.out);
    }
}
