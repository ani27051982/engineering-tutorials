package com.tutorials.controlplane.control;

import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.SettingsFile;
import com.tutorials.controlplane.settings.SigningKey;
import com.tutorials.controlplane.store.ObjectStore;
import com.tutorials.controlplane.store.StoreException;
import com.tutorials.controlplane.store.StoredObject;
import com.tutorials.controlplane.support.StepHook;
import com.tutorials.controlplane.support.TimeSource;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/**
 * Writes the complete settings into the object store every few seconds, whether something has
 * changed or not. There is no list of changes to work off, so there is nothing to fall behind
 * with, nothing to lose and no second way of working for bad days.
 *
 * <p>One cycle, for each of the two groups: write a new file next to the old one, then move the
 * pointer. Whoever dies in between leaves a file that nobody looks at.
 *
 * <p>Two publishers may run, and a lease lets one of them work. The lease alone is not enough: its
 * holder can fall asleep and wake up after it has ended. So the pointer is what decides. It holds
 * the term of its writer, and it is only replaced by compare-and-set.
 *
 * @author Animesh Kumar Dubey
 */
public final class Publisher {

    /** Files that stay, so that a slow reader still finds the one it has just been sent to. */
    static final int KEPT = 5;

    /** What a cycle came to. */
    public enum Outcome {
        /** Both files are written and both pointers moved. */
        PUBLISHED,
        /** Somebody else has the lease. */
        STANDBY,
        /** Somebody else has published in the meantime; this one was too slow. */
        OVERTAKEN,
        /** The store holds a newer version or a higher term than the database: the database has lost something. */
        DATABASE_BEHIND,
        /** The object store did not answer. */
        STORE_DOWN
    }

    private final String name;
    private final SettingsDatabase db;
    private final ObjectStore store;
    private final Layout layout;
    private final SigningKey key;
    private final TimeSource clock;
    private final long leaseMs;
    private final StepHook hook;
    private final Map<Outcome, Long> outcomes = new EnumMap<>(Outcome.class);

    /**
     * Creates a publisher.
     *
     * @param name    who it is; every start of the process needs a new name
     * @param db      tells which version each group should have
     * @param store   where the files go
     * @param layout  the slots of the files
     * @param key     signs the files
     * @param clock   for the time in the files; nothing is decided by it
     * @param leaseMs how long the lease lasts, some cycles
     * @param hook    called after each step
     */
    public Publisher(String name, SettingsDatabase db, ObjectStore store, Layout layout, SigningKey key,
                     TimeSource clock, long leaseMs, StepHook hook) {
        this.name = name;
        this.db = db;
        this.store = store;
        this.layout = layout;
        this.key = key;
        this.clock = clock;
        this.leaseMs = leaseMs;
        this.hook = hook;
    }

    /**
     * One round. It never repeats anything by itself; the next round does.
     *
     * @return what came of it
     */
    public Outcome cycle() {
        Outcome outcome = Outcome.PUBLISHED;
        Optional<SettingsDatabase.Lease> lease = db.lease(name, leaseMs);
        hook.after("the lease is checked");
        if (lease.isEmpty()) {
            outcome = Outcome.STANDBY;
        }
        try {
            for (Group group : Group.values()) {
                if (outcome == Outcome.PUBLISHED) {
                    outcome = publish(group, lease.orElseThrow().term());
                }
            }
        } catch (StoreException e) {
            outcome = Outcome.STORE_DOWN;
        }
        synchronized (this) {
            outcomes.merge(outcome, 1L, Long::sum);
        }
        return outcome;
    }

    private Outcome publish(Group group, long term) throws StoreException {
        Optional<StoredObject> old = store.get(Pointer.name(group));
        Optional<Pointer> before = old.flatMap(o -> Pointer.parse(o.bytes()));
        SettingsDatabase.Version wanted = db.wanted(group);
        hook.after("the pointer is read");
        if (before.isPresent() && before.get().term() > term) {
            // A higher term belongs to a publisher that took over. If the database has never given it to anybody, the
            // database is the one that is late.
            return db.behind(before.get().term()) ? Outcome.DATABASE_BEHIND : Outcome.OVERTAKEN;
        }
        if (before.isPresent() && before.get().version() > wanted.number()) {
            return Outcome.DATABASE_BEHIND;
        }
        long cycle = before.map(Pointer::cycle).orElse(0L) + 1;
        SettingsFile file = SettingsFile.write(layout, group, wanted.number(), clock.nowMs(), wanted.bigDeletionAt(),
                wanted.settings(), key);
        String object = String.format("settings-%s-%010d-%08d", group.label(), cycle, term);
        store.put(object, file.bytes());
        hook.after("the file is written aside");
        Pointer now = new Pointer(object, term, cycle, wanted.number());
        if (!store.putIf(Pointer.name(group), now.bytes(), old.map(StoredObject::tag).orElse(null))) {
            return Outcome.OVERTAKEN;
        }
        hook.after("the pointer is moved");
        String keepFrom = String.format("settings-%s-%010d", group.label(), Math.max(0, cycle - KEPT + 1));
        for (String name : store.list("settings-" + group.label() + "-")) {
            if (name.compareTo(keepFrom) < 0) {
                store.delete(name);
            }
        }
        hook.after("old files are removed");
        return Outcome.PUBLISHED;
    }

    /** @return how often each outcome has happened */
    public synchronized Map<Outcome, Long> outcomes() {
        return new EnumMap<>(outcomes);
    }
}
