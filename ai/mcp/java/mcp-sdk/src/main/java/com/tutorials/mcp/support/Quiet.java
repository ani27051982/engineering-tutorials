package com.tutorials.mcp.support;

/**
 * Keeps demo output readable.
 *
 * <p>The SDK logs through the SLF4J API only. With no SLF4J provider on the class path, SLF4J prints
 * a "no providers found" notice on the first log call. Selecting its built-in no-op provider
 * explicitly silences it. In production you would add a real provider (Logback, Log4j 2) instead and
 * route it to <b>stderr</b> in stdio servers, because stdout carries the protocol.
 *
 * @author Animesh Kumar Dubey
 */
public final class Quiet {

    private Quiet() {
    }

    /** Call first thing in {@code main}, before any SDK class logs. */
    public static void logging() {
        if (System.getProperty("slf4j.provider") == null) {
            System.setProperty("slf4j.provider", "org.slf4j.helpers.NOP_FallbackServiceProvider");
        }
        // ...and do not announce that choice either.
        if (System.getProperty("slf4j.internal.verbosity") == null) {
            System.setProperty("slf4j.internal.verbosity", "WARN");
        }
    }

    /** Strong reference: java.util.logging forgets the level of a logger that gets garbage collected. */
    private static final java.util.logging.Logger TOMCAT = java.util.logging.Logger.getLogger("org.apache");

    /** Same, for the web-app class loader's leak detector. */
    private static final java.util.logging.Logger TOMCAT_LOADER =
            java.util.logging.Logger.getLogger("org.apache.catalina.loader");

    /**
     * Embedded Tomcat logs every start and stop at INFO through java.util.logging; keep warnings only.
     * Its leak detector also warns about Reactor's shared worker threads on every stop: they belong
     * to the JVM, not to the (empty) web application, so those warnings are noise here.
     */
    public static void tomcat() {
        TOMCAT.setLevel(java.util.logging.Level.WARNING);
        TOMCAT_LOADER.setLevel(java.util.logging.Level.SEVERE);
    }
}
