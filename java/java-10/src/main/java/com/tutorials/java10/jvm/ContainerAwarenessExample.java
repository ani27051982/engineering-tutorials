package com.tutorials.java10.jvm;

import com.sun.management.HotSpotDiagnosticMXBean;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.util.List;

/**
 * Container awareness of the JVM (JDK-8146115, JVM / tooling, Java 10), read through the
 * {@code HotSpotDiagnosticMXBean} API.
 *
 * <p>Before Java 10, a JVM in a Docker container sized its heap and thread pools from the
 * <em>host's</em> memory and CPU count, so a container limited to 1 CPU and 512 MB could start a
 * JVM that planned for 64 CPUs and a 16 GB heap, and was then killed by the kernel. Java 10:
 * <ul>
 *   <li>reads the cgroup limits on Linux ({@code -XX:+UseContainerSupport}, on by default), so
 *       {@code Runtime.availableProcessors()} and the default heap follow the container;</li>
 *   <li>adds {@code -XX:ActiveProcessorCount=N} to override the CPU count the JVM uses;</li>
 *   <li>adds {@code -XX:MaxRAMPercentage}, {@code -XX:InitialRAMPercentage} and
 *       {@code -XX:MinRAMPercentage} (percent of available memory, replacing the awkward
 *       {@code MaxRAMFraction=4} style of "one quarter").</li>
 * </ul>
 * This example prints the documented defaults of the new flags and checks they are defaults
 * (not set on the command line). {@code JvmToolingIntegrationTest} launches child JVMs with the
 * flags to show their effect.
 *
 * @author Animesh Kumar Dubey
 */
public final class ContainerAwarenessExample {

    /** The flags introduced (or made usable for containers) in Java 10. */
    public static final List<String> FLAGS = List.of("MaxRAMPercentage", "InitialRAMPercentage", "MinRAMPercentage",
            "ActiveProcessorCount");

    private ContainerAwarenessExample() {
    }

    /**
     * Reads one VM flag through the HotSpot diagnostic MXBean.
     *
     * @param name flag name without -XX:
     * @return "value (origin)", e.g. "25.0 (DEFAULT)"
     */
    public static String flag(String name) {
        HotSpotDiagnosticMXBean bean = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
        var option = bean.getVMOption(name); // IllegalArgumentException if the JVM has no such flag
        return option.getValue() + " (" + option.getOrigin() + ")";
    }

    /**
     * The CPU count the JVM uses: the container's limit, or ActiveProcessorCount when given.
     *
     * @return availableProcessors(), always at least 1
     */
    public static int processors() {
        return Runtime.getRuntime().availableProcessors();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Container awareness flags (JVM / tooling, Java 10) ==");
        for (var name : FLAGS) {
            out.println(name + " = " + flag(name));
        }
        out.println("availableProcessors() >= 1: " + (processors() >= 1));
        out.println("try: java -XX:ActiveProcessorCount=2 -XX:MaxRAMPercentage=50 ...");
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
