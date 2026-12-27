package com.tutorials.java23.generationalzgcdefault;

import java.io.PrintStream;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;

/**
 * ZGC: generational mode by default (JEP 474, Java 23, JVM feature): {@code -XX:+UseZGC} now
 * selects <em>generational</em> ZGC; the old single-generation mode needs
 * {@code -XX:-ZGenerational} and is deprecated (it was removed in Java 24, JEP 490).
 *
 * <p>Generational ZGC arrived in Java 21 (JEP 439) as an opt-in. It collects young objects more
 * often than old ones, which cuts CPU and memory overhead for typical workloads while keeping ZGC's
 * sub-millisecond pauses. After two releases of experience it became the default, so a plain
 * {@code java -XX:+UseZGC} gets the better collector without any extra flag.
 *
 * <p>No Java API changed. A program can see the mode through its garbage-collector MXBeans:
 * generational ZGC registers {@code "ZGC Minor Cycles"}/{@code "ZGC Major Cycles"} (and pauses);
 * the old mode registered {@code "ZGC Cycles"}/{@code "ZGC Pauses"}. {@code JvmOptionsIntegrationTest}
 * starts child JVMs and runs {@code main("--probe")} to check it for real.
 *
 * @author Animesh Kumar Dubey
 */
public final class GenerationalZgcDefaultExample {

    private GenerationalZgcDefaultExample() {
    }

    /**
     * Sorted names of this JVM's garbage-collector MXBeans.
     *
     * @return the names
     */
    public static List<String> collectorNames() {
        List<String> names = new ArrayList<>();
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            names.add(bean.getName());
        }
        names.sort(null);
        return names;
    }

    /**
     * Classifies collector bean names.
     *
     * @param names bean names
     * @return "generational ZGC", "non-generational ZGC" or "not ZGC"
     */
    public static String classify(List<String> names) {
        if (names.stream().anyMatch(n -> n.startsWith("ZGC Minor"))) {
            return "generational ZGC";
        }
        return names.stream().anyMatch(n -> n.startsWith("ZGC")) ? "non-generational ZGC" : "not ZGC";
    }

    /**
     * What each command line selects in Java 21 and in Java 23.
     *
     * @return one line per flag combination
     */
    public static List<String> modeTable() {
        return List.of(
                "-XX:+UseZGC                      Java 21: non-generational | Java 23: generational",
                "-XX:+UseZGC -XX:+ZGenerational   Java 21: generational     | Java 23: generational",
                "-XX:+UseZGC -XX:-ZGenerational   Java 21: non-generational | Java 23: non-generational (deprecated, warns)");
    }

    /**
     * Prints the walkthrough (not this JVM's collectors, which depend on the machine).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== ZGC generational mode by default (Java 23, JEP 474, JVM) ==");
        modeTable().forEach(out::println);
        out.println("[ZGC Major Cycles, ZGC Minor Cycles] -> " + classify(List.of("ZGC Major Cycles", "ZGC Minor Cycles")));
        out.println("[ZGC Cycles, ZGC Pauses] -> " + classify(List.of("ZGC Cycles", "ZGC Pauses")));
    }

    /**
     * Runs the demo, or with {@code --probe} prints this JVM's collectors and mode.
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
