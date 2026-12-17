package com.mr;

/**
 * Java 9 copy of the class, stored under META-INF/versions/9/ in the multi-release JAR. A Java 9+
 * runtime loads this one instead of the base copy, so it may use Java 9 APIs such as
 * {@code ProcessHandle} while the same JAR still works on Java 8.
 *
 * @author Animesh Kumar Dubey
 */
public final class Version {

    private Version() {
    }

    /**
     * Says which copy of the class was loaded, using a Java 9 API to prove it.
     *
     * @return "Java 9+ implementation (ProcessHandle available: true)"
     */
    public static String describe() {
        return "Java 9+ implementation (ProcessHandle available: " + (ProcessHandle.current().pid() > 0) + ")";
    }
}
