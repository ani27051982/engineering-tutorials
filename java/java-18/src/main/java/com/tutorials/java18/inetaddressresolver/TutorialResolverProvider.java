package com.tutorials.java18.inetaddressresolver;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolverProvider;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * JEP 418 (Standard in Java 18): a pluggable resolver for {@link InetAddress} host names.
 *
 * <p>Before Java 18 {@code InetAddress.getByName("db.internal")} always asked the operating
 * system (hosts file + DNS). Tests that wanted fake host names had to edit /etc/hosts, and
 * projects such as a pure-Java DNS client or a virtual-thread-friendly resolver had no hook.
 *
 * <p>Java 18 adds the {@code java.net.spi} SPI:
 * <ul>
 *   <li>{@link InetAddressResolverProvider}: found with {@link java.util.ServiceLoader}
 *       (a {@code META-INF/services/java.net.spi.InetAddressResolverProvider} file on the class
 *       path, or {@code provides} in a module). The JDK asks it <em>once</em>, on the first
 *       look-up, for an {@link InetAddressResolver}; if none is found the built-in one is used.</li>
 *   <li>{@link InetAddressResolver}: two methods, name to addresses and address to name.</li>
 *   <li>{@link InetAddressResolverProvider.Configuration}: hands the provider the built-in
 *       resolver, so a custom one can answer some names and delegate the rest.</li>
 * </ul>
 *
 * <p>This provider answers names under {@code .tutorial.test} from a fixed table (handy for
 * tests: no DNS, no hosts file) and delegates everything else to the platform resolver.
 * samples/inet-resolver/META-INF/services registers it for a JVM started with that folder on
 * the class path (see the integration test).
 *
 * @author Animesh Kumar Dubey
 */
public final class TutorialResolverProvider extends InetAddressResolverProvider {

    /** The suffix this resolver is responsible for. */
    public static final String SUFFIX = ".tutorial.test";

    /** Fixed table: host name to IPv4 address (sorted, so printing it is deterministic). */
    static final Map<String, byte[]> TABLE = new TreeMap<>(Map.of(
            "app.tutorial.test", new byte[] {10, 0, 0, 7},
            "db.tutorial.test", new byte[] {10, 0, 0, 8},
            // Points at this machine, so a test can open a real connection using a made-up name.
            "web.tutorial.test", new byte[] {127, 0, 0, 1}));

    /** A public no-argument constructor is required by {@link java.util.ServiceLoader}. */
    public TutorialResolverProvider() {
    }

    /** Called once by the JDK; returns a resolver that may delegate to the built-in one. */
    @Override
    public InetAddressResolver get(Configuration configuration) {
        return withFallback(configuration.builtinResolver());
    }

    /**
     * The resolver this provider installs, with an explicit fallback. The JDK's
     * {@link Configuration} is a sealed interface (only the JDK can create one), so tests and the
     * demo use this factory to plug in a predictable fallback instead of the OS resolver.
     */
    public static InetAddressResolver withFallback(InetAddressResolver fallback) {
        return new TableResolver(fallback);
    }

    /** A name for diagnostics (the JDK may show it in error messages). */
    @Override
    public String name() {
        return "tutorial-table-resolver";
    }

    /** The resolver itself: table first, platform resolver for everything else. */
    static final class TableResolver implements InetAddressResolver {
        private final InetAddressResolver fallback;

        TableResolver(InetAddressResolver fallback) {
            this.fallback = fallback;
        }

        /** Answers names under the tutorial suffix from the table; everything else goes to the fallback. */
        @Override
        public Stream<InetAddress> lookupByName(String host, LookupPolicy policy) throws UnknownHostException {
            String name = host.toLowerCase(java.util.Locale.ROOT);
            if (!name.endsWith(SUFFIX)) {
                return fallback.lookupByName(host, policy);
            }
            byte[] ipv4 = TABLE.get(name);
            // The policy says which address families the caller accepts (IPV4, IPV6, ordering).
            boolean ipv4Allowed = (policy.characteristics() & LookupPolicy.IPV4) != 0;
            if (ipv4 == null || !ipv4Allowed) {
                // An empty answer is not allowed: unknown names must throw.
                throw new UnknownHostException(host + " is not in the tutorial table");
            }
            return Stream.of(InetAddress.getByAddress(host, ipv4));
        }

        /** Reverse look-up: finds the table entry whose address matches. */
        @Override
        public String lookupByAddress(byte[] addr) throws UnknownHostException {
            Optional<String> name = TABLE.entrySet().stream()
                    .filter(e -> Arrays.equals(e.getValue(), addr))
                    .map(Map.Entry::getKey)
                    .findFirst();
            if (name.isPresent()) {
                return name.get();
            }
            return fallback.lookupByAddress(addr);
        }
    }
}
