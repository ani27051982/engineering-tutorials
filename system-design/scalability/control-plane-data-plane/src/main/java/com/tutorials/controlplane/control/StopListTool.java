package com.tutorials.controlplane.control;

import com.tutorials.controlplane.settings.Customer;
import com.tutorials.controlplane.settings.FileChecks;
import com.tutorials.controlplane.settings.Refused;
import com.tutorials.controlplane.settings.SettingsFile;
import com.tutorials.controlplane.settings.SigningKey;
import com.tutorials.controlplane.settings.StopList;
import com.tutorials.controlplane.settings.TrustedKeys;
import com.tutorials.controlplane.store.ObjectStore;
import com.tutorials.controlplane.store.StoreException;
import com.tutorials.controlplane.store.StoredObject;
import com.tutorials.controlplane.support.Hashing;
import com.tutorials.controlplane.support.TimeSource;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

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
     * @param settings checks the settings file in which {@link #stopCustomer} looks up the keys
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
        return change(Set.of(Hashing.sha256Hex(text)), true);
    }

    /**
     * Stops all keys that a customer has in the published settings.
     *
     * @param name the customer
     * @return version of the new stop list
     */
    public long stopCustomer(String name) {
        return change(keysOf(name), true);
    }

    /**
     * Takes all keys of a customer off the list. To be done once they are out of the settings, so that
     * the list never fills up.
     *
     * @param name the customer
     * @return version of the new stop list
     */
    public long allowCustomer(String name) {
        return change(keysOf(name), false);
    }

    private Set<String> keysOf(String name) {
        try {
            Optional<Pointer> pointer = store.get(Pointer.name(settings.group()))
                    .flatMap(o -> Pointer.parse(o.bytes()));
            Optional<StoredObject> file = pointer.isEmpty() ? Optional.empty() : store.get(pointer.get().object());
            if (file.isEmpty()) {
                throw new Rejected(503, "no_settings", "there is no settings file to look the customer up in");
            }
            SettingsFile now = settings.check(file.get().bytes(), null);
            Customer c = now.settings().customer(name);
            if (c == null) {
                throw new Rejected(404, "unknown_customer", "there is no customer " + name);
            }
            return c.oldKey() == null ? Set.of(c.key().hash()) : Set.of(c.key().hash(), c.oldKey().hash());
        } catch (StoreException | Refused e) {
            throw new Rejected(503, "no_settings", "the settings file cannot be used: " + e.getMessage());
        }
    }

    private long change(Set<String> hashes, boolean stop) {
        try {
            for (int i = 0; i < ATTEMPTS; i++) {
                Optional<StoredObject> old = store.get(OBJECT);
                StopList now = old.isEmpty() ? null
                        : StopList.check(old.get().bytes(), new TrustedKeys(key.publicKey()), null);
                Set<String> all = new HashSet<>(now == null ? List.of() : now.hashes());
                if (stop) {
                    all.addAll(hashes);
                } else {
                    all.removeAll(hashes);
                }
                if (all.size() > StopList.SLOTS) {
                    throw new Rejected(422, "full", "the stop list has room for " + StopList.SLOTS + " keys");
                }
                StopList next = StopList.write(now == null ? 1 : now.version() + 1, clock.nowMs(), all, key);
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
