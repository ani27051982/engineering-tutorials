package com.tutorials.controlplane.settings;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

/**
 * Everything that the gateways need to know, in one immutable value. The lists are always sorted
 * by name, so equal settings are equal values and give equal bytes in the file.
 *
 * @param backends  the services
 * @param routes    which path goes where
 * @param customers who may call
 * @param switches  the features
 * @author Animesh Kumar Dubey
 */
public record Settings(List<Backend> backends, List<Route> routes, List<Customer> customers,
                       List<FeatureSwitch> switches) {

    /** Copies and sorts the lists. */
    public Settings {
        backends = sorted(backends, Backend::name);
        routes = sorted(routes, Route::prefix);
        customers = sorted(customers, Customer::name);
        switches = sorted(switches, FeatureSwitch::name);
    }

    /** @return settings with nothing in them; no server ever serves from these */
    public static Settings empty() {
        return new Settings(List.of(), List.of(), List.of(), List.of());
    }

    private static <T> List<T> sorted(List<T> items, Function<T, String> name) {
        return items.stream().sorted(Comparator.comparing(name)).toList();
    }

    private static <T> List<T> replaced(List<T> items, Function<T, String> name, String which, T by) {
        List<T> out = new ArrayList<>(items);
        out.removeIf(item -> name.apply(item).equals(which));
        if (by != null) {
            out.add(by);
        }
        return out;
    }

    /**
     * Adds or replaces a backend.
     *
     * @param name whose entry
     * @param by   the new entry, or null to remove it
     * @return the changed settings
     */
    public Settings withBackend(String name, Backend by) {
        return new Settings(replaced(backends, Backend::name, name, by), routes, customers, switches);
    }

    /**
     * Adds or replaces a route.
     *
     * @param prefix whose entry
     * @param by     the new entry, or null to remove it
     * @return the changed settings
     */
    public Settings withRoute(String prefix, Route by) {
        return new Settings(backends, replaced(routes, Route::prefix, prefix, by), customers, switches);
    }

    /**
     * Adds or replaces a customer.
     *
     * @param name whose entry
     * @param by   the new entry, or null to remove it
     * @return the changed settings
     */
    public Settings withCustomer(String name, Customer by) {
        return new Settings(backends, routes, replaced(customers, Customer::name, name, by), switches);
    }

    /**
     * Adds or replaces a feature switch.
     *
     * @param name whose entry
     * @param by   the new entry, or null to remove it
     * @return the changed settings
     */
    public Settings withSwitch(String name, FeatureSwitch by) {
        return new Settings(backends, routes, customers, replaced(switches, FeatureSwitch::name, name, by));
    }

    /**
     * Finds a customer.
     *
     * @param name the name
     * @return the customer, or null
     */
    public Customer customer(String name) {
        return customers.stream().filter(c -> c.name().equals(name)).findFirst().orElse(null);
    }

    /** @return how many entries there are in all */
    public int entries() {
        return backends.size() + routes.size() + customers.size() + switches.size();
    }
}
