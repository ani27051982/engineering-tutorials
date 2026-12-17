package com.tutorials.java8.jvm;

import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.util.ArrayList;
import java.util.List;

/**
 * Removal of the permanent generation (JEP 122, JVM change in Java 8), checked at runtime.
 *
 * <p>Up to Java 7, HotSpot kept class metadata in a fixed-size "PermGen" area inside the heap,
 * sized with {@code -XX:PermSize}/{@code -XX:MaxPermSize}; applications that loaded many classes
 * (app servers, redeploys) died with {@code OutOfMemoryError: PermGen space}. Java 8 moves class
 * metadata to <em>Metaspace</em> in native memory, which grows on demand. The old flags are
 * ignored with a warning; {@code -XX:MaxMetaspaceSize} caps the new area (unlimited by default).
 *
 * <p>This is a JVM change with no new API, so the lesson checks it through the
 * {@link java.lang.management} memory pool beans: on Java 8 HotSpot there is a "Metaspace" pool
 * and no pool whose name contains "Perm Gen". The integration suite additionally launches a
 * child JVM with {@code -XX:PermSize} to show the "support was removed in 8.0" warning.
 *
 * @author Animesh Kumar Dubey
 */
public final class MetaspaceExample {

    private MetaspaceExample() {
    }

    /**
     * Names of the memory pools that hold class metadata (non-heap pools named Metaspace or
     * Perm Gen).
     *
     * @return the matching pool names, sorted
     */
    public static List<String> metadataPools() {
        List<String> names = new ArrayList<>();
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            String n = pool.getName();
            if (n.contains("Metaspace") || n.contains("Perm Gen")) {
                names.add(n);
            }
        }
        java.util.Collections.sort(names);
        return names;
    }

    /**
     * Whether a pool named exactly "Metaspace" exists.
     *
     * @return true on HotSpot 8 and later
     */
    public static boolean hasMetaspace() {
        return metadataPools().contains("Metaspace");
    }

    /**
     * Whether any PermGen pool exists.
     *
     * @return false on HotSpot 8 and later
     */
    public static boolean hasPermGen() {
        for (String n : metadataPools()) {
            if (n.contains("Perm Gen")) {
                return true;
            }
        }
        return false;
    }

    /** Prints the walkthrough; deterministic on HotSpot JDK 8, the version this module targets. */
    public static void demo(PrintStream out) {
        out.println("== Metaspace replaces PermGen (JEP 122, JVM change in Java 8) ==");
        out.println("class metadata pools: " + metadataPools());
        out.println("Metaspace pool present: " + hasMetaspace());
        out.println("PermGen pool present: " + hasPermGen());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
