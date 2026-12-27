package com.tutorials.controlplane.control;

import com.tutorials.controlplane.settings.Customer;
import com.tutorials.controlplane.settings.FileChecks;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Refused;
import com.tutorials.controlplane.settings.SigningKey;
import com.tutorials.controlplane.settings.StopList;
import com.tutorials.controlplane.settings.TrustedKeys;
import com.tutorials.controlplane.store.ObjectStore;
import com.tutorials.controlplane.store.StoreException;
import com.tutorials.controlplane.store.StoredObject;
import com.tutorials.controlplane.support.Hashing;
import com.tutorials.controlplane.support.TimeSource;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Stops a customer key without the admin system. It needs the object store and its own signing
 * key, and nothing else: no database, no drafts, no publisher. The list itself is its only state.
 *
 * @author Animesh Kumar Dubey
 */
public final class StopListTool {

    /** Name of the stop list in the object store. */
    public static final String OBJECT = "stop-list";

    private static final int ATTEMPTS = 5;

    private final ObjectStore store;
    private final SigningKey key;
    private final TimeSource clock;
    private final FileChecks settings;

    /**
     * Creates the tool.
     *
     * @param store    where the list is
     * @param key      signs the list; a different key than that of the settings
     * @param clock    for the time in the list
     * @param settings checks the settings files in which {@link #stopCustomer} looks up the keys
     */
    public StopListTool(ObjectStore store, SigningKey key, TimeSource clock, FileChecks settings) {
        this.store = store;
        this.key = key;
        this.clock = clock;
        this.settings = settings;
    }

    /**
     * Stops a key by its text.
     *
     * @param text the key
     * @return version of the new stop list
     */
    public long stopKey(String text) {
        return change(all -> all.add(Hashing.sha256Hex(text)));
    }

    /**
     * Stops all keys that a customer has in the published settings: in those that all servers have, and in those that
     * are being tried out.
     *
     * @param name the customer
     * @return version of the new stop list
     */
    public long stopCustomer(String name) {
        Set<String> hashes = keysOf(name);
        return change(all -> all.addAll(hashes));
    }

    /**
     * Takes the keys that a customer has in the published settings off the list, after a false alarm.
     *
     * @param name the customer
     * @return version of the new stop list
     */
    public long allowCustomer(String name) {
        Set<String> hashes = keysOf(name);
        return change(all -> all.removeAll(hashes));
    }

    /**
     * Takes all keys off the list that are in no published settings any more, so that the list does not fill up. A
     * rollback to settings that still have such a key brings it back, so this is a decision and not a routine.
     * The same goes for a server that has not taken the newest settings, for example because its disk is full.
     *
     * @return version of the new stop list
     */
    public long allowUnused() {
        Set<String> used = new HashSet<>();
        published().forEach(customer -> addKeys(used, customer));
        return change(all -> all.retainAll(used));
    }

    private Set<String> keysOf(String name) {
        Set<String> out = new HashSet<>();
        published().stream().filter(c -> c.name().equals(name)).forEach(c -> addKeys(out, c));
        if (out.isEmpty()) {
            throw new Rejected(404, "unknown_customer", "there is no customer " + name);
        }
        return out;
    }

    private static void addKeys(Set<String> to, Customer c) {
        to.add(c.key().hash());
        if (c.oldKey() != null) {
            to.add(c.oldKey().hash());
        }
    }

    /** The customers in the files of both groups. While a version is tried out, these are not the same. */
    private List<Customer> published() {
        List<Customer> out = new ArrayList<>();
        try {
            for (Group group : Group.values()) {
                Optional<Pointer> pointer = store.get(Pointer.name(group)).flatMap(o -> Pointer.parse(o.bytes()));
                Optional<StoredObject> file = pointer.isEmpty() ? Optional.empty() : store.get(pointer.get().object());
                if (file.isEmpty()) {
                    throw new Rejected(503, "no_settings", "there is no settings file to look the customer up in");
                }
                out.addAll(settings.forGroup(group).check(file.get().bytes(), null).settings().customers());
            }
            return out;
        } catch (StoreException | Refused e) {
            throw new Rejected(503, "no_settings", "the settings file cannot be used: " + e.getMessage());
        }
    }

    private long change(Consumer<Set<String>> how) {
        try {
            for (int i = 0; i < ATTEMPTS; i++) {
                Optional<StoredObject> old = store.get(OBJECT);
                StopList now = old.isEmpty() ? null
                        : StopList.check(old.get().bytes(), new TrustedKeys(key.publicKey()), null);
                Set<String> all = new HashSet<>(now == null ? List.of() : now.hashes());
                how.accept(all);
                if (all.size() > StopList.SLOTS) {
                    throw new Rejected(422, "full", "the stop list has room for " + StopList.SLOTS + " keys");
                }
                // The number is the time, so it also grows if the store has lost the list or has it from a backup.
                // Counted from the list alone, it would be older than what the servers have, and they would refuse it.
                long time = clock.nowMs();
                StopList next = StopList.write(now == null ? time : Math.max(time, now.version() + 1), time, all, key);
                if (store.putIf(OBJECT, next.bytes(), old.map(StoredObject::tag).orElse(null))) {
                    return next.version();
                }
            }
            throw new Rejected(409, "busy", "somebody else changes the stop list all the time");
        } catch (StoreException | Refused e) {
            throw new Rejected(503, "store", "the stop list cannot be changed: " + e.getMessage());
        }
    }
}
