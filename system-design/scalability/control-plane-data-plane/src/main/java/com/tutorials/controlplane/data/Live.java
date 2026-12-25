package com.tutorials.controlplane.data;

import com.tutorials.controlplane.settings.ApiKey;
import com.tutorials.controlplane.settings.Backend;
import com.tutorials.controlplane.settings.Customer;
import com.tutorials.controlplane.settings.FeatureSwitch;
import com.tutorials.controlplane.settings.Route;
import com.tutorials.controlplane.settings.SettingsFile;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * One version of the settings, ready for requests. It never changes. A request takes the
 * reference once and uses this object to its end, so it can never see half of one version and
 * half of another.
 *
 * @author Animesh Kumar Dubey
 */
public final class Live {

    /** Where a server got its settings from. */
    public enum Source {
        /** Its own copy on disk. */
        DISK,
        /** The object store. */
        STORE,
        /** The copy that is part of the release image. */
        IMAGE
    }

    /**
     * Whose key it is.
     *
     * @param customer the customer
     * @param key      the key with its end
     */
    public record Owner(Customer customer, ApiKey key) {
    }

    private final SettingsFile file;
    private final Source source;
    private final Map<String, Owner> owners = new HashMap<>();
    private final Map<String, Backend> backends;
    private final List<Route> routes;
    private final List<String> features;

    /**
     * Builds the look-up tables.
     *
     * @param file   a file that has passed the checks
     * @param source where it came from
     */
    public Live(SettingsFile file, Source source) {
        this.file = file;
        this.source = source;
        for (Customer c : file.settings().customers()) {
            // A file that skipped the checks (only in the examples) may lack a key.
            if (c.key() != null) {
                owners.put(c.key().hash(), new Owner(c, c.key()));
            }
            if (c.oldKey() != null) {
                owners.put(c.oldKey().hash(), new Owner(c, c.oldKey()));
            }
        }
        backends = file.settings().backends().stream().collect(Collectors.toMap(Backend::name, b -> b, (a, b) -> a));
        features = file.settings().switches().stream().filter(FeatureSwitch::on).map(FeatureSwitch::name).toList();
        // The longest prefix first, so the first one that covers a path is the right one.
        routes = file.settings().routes().stream()
                .filter(r -> r.onlyIf().isEmpty() || features.contains(r.onlyIf()))
                .sorted(Comparator.comparingInt((Route r) -> r.prefix().length()).reversed()).toList();
    }

    /** @return the file behind it */
    public SettingsFile file() {
        return file;
    }

    /** @return the version */
    public long version() {
        return file.version();
    }

    /** @return where it came from */
    public Source source() {
        return source;
    }

    /** @return names of the features that are on */
    public List<String> features() {
        return features;
    }

    /**
     * Finds the owner of a key.
     *
     * @param hash SHA-256 of the key
     * @return the owner, or null
     */
    public Owner owner(String hash) {
        return owners.get(hash);
    }

    /**
     * Finds the route of a path.
     *
     * @param path the path
     * @return the longest one that covers it and whose feature is on, or null
     */
    public Route route(String path) {
        for (Route r : routes) {
            if (r.covers(path)) {
                return r;
            }
        }
        return null;
    }

    /**
     * Finds a backend.
     *
     * @param name its name
     * @return the backend, or null
     */
    public Backend backend(String name) {
        return backends.get(name);
    }
}
