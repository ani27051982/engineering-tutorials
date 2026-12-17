package com.tutorials.java18.inetaddressresolver;

import java.io.PrintStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolver.LookupPolicy;
import java.net.spi.InetAddressResolverProvider;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Walkthrough for JEP 418: drives {@link TutorialResolverProvider} directly, the way the JDK does.
 *
 * <p>The JDK picks the system-wide resolver once per JVM, so a demo cannot swap it at run time.
 * Instead this class plays the JDK's part: it takes the resolver the provider would install,
 * with a stub (it knows only {@code localhost}) in place of the built-in OS resolver, and looks
 * names up ({@link InetAddressResolverProvider.Configuration} is sealed: only the JDK creates
 * it). {@link #printSystemLookups} is the other half: in a JVM that has the provider registered
 * (see {@code samples/inet-resolver} and {@link SystemLookupMain}) it uses plain
 * {@link InetAddress#getByName} and the table answers.
 *
 * @author Animesh Kumar Dubey
 */
public final class ResolverExample {

    private ResolverExample() {
    }

    /** A predictable stand-in for the OS resolver: only {@code localhost} -> 127.0.0.1. */
    public static InetAddressResolver stubBuiltin() {
        return new InetAddressResolver() {
            /** Only localhost resolves, so tests never depend on real DNS. */
            @Override
            public Stream<InetAddress> lookupByName(String host, LookupPolicy policy) throws UnknownHostException {
                if (host.equals("localhost")) {
                    return Stream.of(InetAddress.getByAddress(host, new byte[] {127, 0, 0, 1}));
                }
                throw new UnknownHostException(host + " (stub built-in resolver)");
            }

            /** The stub has no reverse look-up. */
            @Override
            public String lookupByAddress(byte[] addr) throws UnknownHostException {
                throw new UnknownHostException("no reverse look-up in the stub");
            }
        };
    }

    /** Resolves {@code host} with the given resolver and IPv4-first policy; "host -> a, b" or the error. */
    public static String resolve(InetAddressResolver resolver, String host) {
        try {
            return host + " -> " + resolver.lookupByName(host, LookupPolicy.of(LookupPolicy.IPV4))
                    .map(InetAddress::getHostAddress)
                    .collect(Collectors.joining(", "));
        } catch (UnknownHostException e) {
            return host + " -> UnknownHostException";
        }
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 18, JEP 418] Internet-address resolution SPI");
        TutorialResolverProvider provider = new TutorialResolverProvider();
        // The JDK would call provider.get(configuration); Configuration is sealed, so use the factory.
        InetAddressResolver resolver = TutorialResolverProvider.withFallback(stubBuiltin());
        out.println("provider name: " + provider.name());
        out.println(resolve(resolver, "app.tutorial.test"));
        out.println(resolve(resolver, "DB.Tutorial.Test"));
        out.println(resolve(resolver, "nope.tutorial.test"));
        out.println(resolve(resolver, "localhost") + "   (delegated to the built-in resolver)");
        try {
            out.println("reverse 10.0.0.8 -> " + resolver.lookupByAddress(new byte[] {10, 0, 0, 8}));
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
        // IPv6-only callers get nothing from an IPv4-only table.
        try {
            resolver.lookupByName("app.tutorial.test", LookupPolicy.of(LookupPolicy.IPV6));
            out.println("IPv6-only look-up -> found");
        } catch (UnknownHostException e) {
            out.println("IPv6-only look-up -> UnknownHostException");
        }
    }

    /**
     * Uses the real {@link InetAddress} API. Meaningful in a JVM whose class path also contains
     * {@code samples/inet-resolver}: the JDK then finds the provider through ServiceLoader and
     * the made-up names resolve without any DNS (see {@link SystemLookupMain}).
     */
    public static void printSystemLookups(PrintStream out) {
        for (String host : new String[] {"app.tutorial.test", "db.tutorial.test"}) {
            try {
                out.println(host + " -> " + InetAddress.getByName(host).getHostAddress());
            } catch (UnknownHostException e) {
                out.println(host + " -> UnknownHostException");
            }
        }
        try {
            // getCanonicalHostName() does a reverse look-up through the installed resolver.
            out.println("10.0.0.7 -> " + InetAddress.getByAddress(new byte[] {10, 0, 0, 7}).getCanonicalHostName());
            InetAddress.getByName("missing.tutorial.test");
            out.println("missing.tutorial.test -> resolved?!");
        } catch (UnknownHostException e) {
            out.println("missing.tutorial.test -> UnknownHostException");
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
