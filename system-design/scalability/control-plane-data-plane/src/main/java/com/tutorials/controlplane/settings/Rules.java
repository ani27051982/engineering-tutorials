package com.tutorials.controlplane.settings;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * What good settings look like. The admin side uses these rules to tell an editor what is wrong,
 * and every data server uses them again on what it gets, because a file can also become bad on
 * the way, for example in the publisher.
 *
 * @author Animesh Kumar Dubey
 */
public final class Rules {

    /** The highest limit of a customer, requests per second. */
    public static final int MAX_PER_SECOND = 10_000;
    /** Below this number of entries, halving them is an ordinary change. */
    static final int SMALL = 10;

    private static final String NAME = "[a-z0-9][a-z0-9-]{0,30}";
    private static final String ADDRESS = "[a-z0-9][a-z0-9.-]{0,24}:[1-9][0-9]{0,4}";
    private static final int LAST_PORT = 65_535;
    private static final String PREFIX = "(/[a-z0-9][a-z0-9-]*)+";

    private Rules() {
    }

    /**
     * Problems in single entries and in their number.
     *
     * @param s      the settings
     * @param layout how much fits into the file
     * @return the problems, for people; empty if there are none
     */
    public static List<String> schema(Settings s, Layout layout) {
        List<String> out = new ArrayList<>();
        limit(out, "backends", s.backends().size(), layout.backends());
        limit(out, "routes", s.routes().size(), layout.routes());
        limit(out, "customers", s.customers().size(), layout.customers());
        limit(out, "switches", s.switches().size(), layout.switches());
        // Never serve empty settings: with them every request would be refused.
        if (s.backends().isEmpty() || s.routes().isEmpty() || s.customers().isEmpty()) {
            out.add("there must be at least one backend, one route and one customer");
        }
        unique(out, "backend", s.backends(), Backend::name);
        unique(out, "route", s.routes(), Route::prefix);
        unique(out, "customer", s.customers(), Customer::name);
        unique(out, "switch", s.switches(), FeatureSwitch::name);
        for (Backend b : s.backends()) {
            named(out, "backend", b.name(), NAME);
            if (b.addresses().isEmpty() || b.addresses().size() > 3
                    || !b.addresses().stream().allMatch(Rules::address)) {
                out.add("backend " + b.name() + ": one to three addresses like host:8080");
            }
        }
        for (Route r : s.routes()) {
            // The length first: on a text of thousands of characters the pattern needs more stack than there is.
            if (r.prefix().length() > 64) {
                out.add("route " + r.prefix() + ": longer than 64 characters");
            } else {
                named(out, "route", r.prefix(), PREFIX);
            }
        }
        Set<String> hashes = new HashSet<>();
        for (Customer c : s.customers()) {
            named(out, "customer", c.name(), NAME);
            if (!c.plan().matches("[a-z]{1,16}") || c.perSecond() < 1 || c.perSecond() > MAX_PER_SECOND) {
                out.add("customer " + c.name() + ": a plan of 1 to 16 letters, and 1 to " + MAX_PER_SECOND
                        + " requests per second");
            }
            if (c.key() == null || !hashes.add(c.key().hash())
                    || c.oldKey() != null && !hashes.add(c.oldKey().hash())) {
                out.add("customer " + c.name() + ": no key, or one that somebody else has");
            }
        }
        s.switches().forEach(w -> named(out, "switch", w.name(), NAME));
        return out;
    }

    /** The pattern alone would let 10.0.0.300:80 and orders-1:99999 pass, and no request can be sent to those. */
    private static boolean address(String text) {
        if (!text.matches(ADDRESS)) {
            return false;
        }
        URI uri = URI.create("http://" + text);
        return uri.getHost() != null && uri.getPort() <= LAST_PORT;
    }

    private static void limit(List<String> out, String what, int n, int room) {
        if (n > room) {
            out.add(n + " " + what + ", the settings file has room for " + room);
        }
    }

    private static <T> void unique(List<String> out, String what, List<T> sorted, Function<T, String> name) {
        for (int i = 1; i < sorted.size(); i++) {
            if (name.apply(sorted.get(i)).equals(name.apply(sorted.get(i - 1)))) {
                out.add(what + " " + name.apply(sorted.get(i)) + " is there twice");
            }
        }
    }

    private static void named(List<String> out, String what, String name, String rule) {
        if (!name.matches(rule)) {
            out.add(what + " \"" + name + "\": not a valid name");
        }
    }

    /**
     * Routes that lead nowhere.
     *
     * @param s the settings
     * @return the problems, for people; empty if there are none
     */
    public static List<String> references(Settings s) {
        Set<String> backends = s.backends().stream().map(Backend::name).collect(Collectors.toSet());
        Set<String> switches = s.switches().stream().map(FeatureSwitch::name).collect(Collectors.toSet());
        List<String> out = new ArrayList<>();
        for (Route r : s.routes()) {
            if (!backends.contains(r.backend())) {
                out.add("route " + r.prefix() + " leads to the unknown backend " + r.backend());
            }
            if (!r.onlyIf().isEmpty() && !switches.contains(r.onlyIf())) {
                out.add("route " + r.prefix() + " asks for the unknown switch " + r.onlyIf());
            }
        }
        return out;
    }

    /**
     * Whether more than half of the customers or of the routes would be gone. Each such change can
     * be right. Far more often something is broken, for example a query that returned one page.
     *
     * @param before the settings so far
     * @param after  the new ones
     * @return the problem, or null
     */
    public static String shrunk(Settings before, Settings after) {
        return shrunk(before.customers().size(), before.routes().size(), after);
    }

    /**
     * The same, if only the numbers are known.
     *
     * @param customers customers so far
     * @param routes    routes so far
     * @param after     the new settings
     * @return the problem, or null
     */
    public static String shrunk(int customers, int routes, Settings after) {
        String problem = shrunk("customers", customers, after.customers().size());
        return problem != null ? problem : shrunk("routes", routes, after.routes().size());
    }

    private static String shrunk(String what, int before, int after) {
        return before >= SMALL && after * 2 < before ? "only " + after + " of " + before + " " + what + " are left"
                : null;
    }
}
