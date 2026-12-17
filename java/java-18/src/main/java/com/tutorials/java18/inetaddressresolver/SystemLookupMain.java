package com.tutorials.java18.inetaddressresolver;

/**
 * Entry point for a JVM that has the provider registered: prints real {@code InetAddress}
 * look-ups so the integration test can see the SPI take over system-wide.
 *
 * <p>Run it with both folders on the class path, for example
 * {@code java -cp target/classes:samples/inet-resolver
 * com.tutorials.java18.inetaddressresolver.SystemLookupMain}. Without the samples folder the
 * names are unknown to the OS and every look-up fails, which shows the provider is what makes
 * the difference.
 *
 * @author Animesh Kumar Dubey
 */
public final class SystemLookupMain {

    private SystemLookupMain() {
    }

    /** Prints the look-ups to standard output. */
    public static void main(String[] args) {
        ResolverExample.printSystemLookups(System.out);
    }
}
