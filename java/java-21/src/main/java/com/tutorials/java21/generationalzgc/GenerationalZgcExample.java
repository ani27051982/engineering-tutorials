package com.tutorials.java21.generationalzgc;

import java.io.PrintStream;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;

/**
 * Generational ZGC (JEP 439, Java 21, JVM feature): ZGC can now keep young and old objects in
 * separate generations, collecting the young ones more often. Opt in with
 * {@code -XX:+UseZGC -XX:+ZGenerational} (it became the default ZGC mode in Java 23, JEP 474).
 *
 * <p>ZGC is the low-latency collector whose pauses stay well under a millisecond regardless of heap
 * size. Without generations it had to mark the whole heap on every cycle; most objects die young,
 * so generational ZGC spends far less CPU and sustains higher allocation rates.
 *
 * <p>There is no Java API for this feature: it is chosen on the command line. What a program
 * <em>can</em> see is the set of garbage collector MXBeans, which differ by mode:
 * <ul>
 *   <li>non-generational ZGC: {@code "ZGC Cycles"} and {@code "ZGC Pauses"};</li>
 *   <li>generational ZGC: {@code "ZGC Minor Cycles"}, {@code "ZGC Minor Pauses"},
 *       {@code "ZGC Major Cycles"}, {@code "ZGC Major Pauses"}.</li>
 * </ul>
 * The integration test launches a child JVM with each flag combination and calls
 * {@code main("--probe")}, which prints the bean names, to check the mode for real.
 *
 * @author Animesh Kumar Dubey
 */
public final class GenerationalZgcExample {

    private GenerationalZgcExample() {
    }

    /**
     * Names of the garbage collector MXBeans of the running JVM, sorted.
     *
     * @return e.g. [ZGC Major Cycles, ZGC Major Pauses, ZGC Minor Cycles, ZGC Minor Pauses]
     */
    public static List<String> collectorNames() {
        List<String> names = new ArrayList<>();
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            names.add(bean.getName());
        }
        names.sort(null); // natural order, so the output is stable
        return names;
    }

    /**
     * Classifies a set of collector bean names.
     *
     * @param names bean names as returned by {@link #collectorNames()}
     * @return "generational ZGC", "non-generational ZGC" or "not ZGC"
     */
    public static String classify(List<String> names) {
        if (names.stream().anyMatch(n -> n.startsWith("ZGC Minor"))) {
            return "generational ZGC";
        }
        if (names.stream().anyMatch(n -> n.startsWith("ZGC"))) {
            return "non-generational ZGC";
        }
        return "not ZGC";
    }

    /**
     * The java command line that selects generational ZGC in Java 21.
     *
     * @param javaExecutable path of the java launcher
     * @param mainClass class to run
     * @return the command as a list, ready for {@link ProcessBuilder}
     */
    public static List<String> generationalZgcCommand(String javaExecutable, String mainClass) {
        return List.of(javaExecutable, "-XX:+UseZGC", "-XX:+ZGenerational", mainClass);
    }

    /**
     * Prints the walkthrough. It does not print the running JVM's collectors (they depend on the
     * machine); it shows how the bean names identify each mode.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Generational ZGC (Java 21, JEP 439, JVM option) ==");
        out.println("enable with: " + String.join(" ", generationalZgcCommand("java", "Main")));
        out.println("[ZGC Cycles, ZGC Pauses] -> " + classify(List.of("ZGC Cycles", "ZGC Pauses")));
        out.println("[ZGC Major Cycles, ZGC Minor Cycles, ...] -> "
                + classify(List.of("ZGC Major Cycles", "ZGC Major Pauses", "ZGC Minor Cycles", "ZGC Minor Pauses")));
        out.println("[G1 Old Generation, G1 Young Generation] -> "
                + classify(List.of("G1 Old Generation", "G1 Young Generation")));
    }

    /**
     * Runs the demo, or with {@code --probe} prints this JVM's collector names and mode (used by the
     * integration test in a child JVM).
     *
     * @param args optional {@code --probe}
     */
    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("--probe")) {
            List<String> names = collectorNames();
            System.out.println(names);
            System.out.println(classify(names));
            return;
        }
        demo(System.out);
    }
}
