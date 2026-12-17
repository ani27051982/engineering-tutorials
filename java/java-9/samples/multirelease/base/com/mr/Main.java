package com.mr;

/**
 * Entry point of the multi-release JAR sample (compiled for Java 8, exists only in the base
 * section). It calls Version, and the JVM picks the copy that matches the running release.
 *
 * @author Animesh Kumar Dubey
 */
public final class Main {

    private Main() {
    }

    /**
     * Prints which Version implementation the runtime loaded.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        System.out.println("Version says: " + Version.describe());
    }
}
