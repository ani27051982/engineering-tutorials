package com.tutorials.controlplane.control;

import com.tutorials.controlplane.settings.ApiKey;
import com.tutorials.controlplane.settings.Backend;
import com.tutorials.controlplane.settings.Customer;
import com.tutorials.controlplane.settings.FeatureSwitch;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.Route;
import com.tutorials.controlplane.settings.Rules;
import com.tutorials.controlplane.settings.Settings;
import com.tutorials.controlplane.support.Hashing;
import com.tutorials.controlplane.support.TimeSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Turns the wishes of operators into versions: a draft collects changes, is checked, and becomes
 * a new version only if nobody else was faster.
 *
 * @author Animesh Kumar Dubey
 */
public final class SettingsService {

    private static final int MAX_DRAFTS = 100;
    /** The file has 32 bits for the end of a key, in seconds. That is enough until 2106. */
    private static final long LAST_END_MS = 0xFFFF_FFFFL * 1000;

    private record Draft(long base, Settings settings) {
    }

    private final SettingsDatabase db;
    private final Layout layout;
    private final Supplier<String> newKey;
    private final TimeSource clock;
    private final Map<Long, Draft> drafts = new LinkedHashMap<>();

    /**
     * Creates the service.
     *
     * @param db     where the versions are
     * @param layout how much fits into the settings file
     * @param newKey makes the text of a new customer key; it must not be possible to guess it
     * @param clock  for the end of old keys
     */
    public SettingsService(SettingsDatabase db, Layout layout, Supplier<String> newKey, TimeSource clock) {
        this.db = db;
        this.layout = layout;
        this.newKey = newKey;
        this.clock = clock;
    }

    /**
     * Starts a draft from the newest version.
     *
     * @return its number
     */
    public synchronized long draft() {
        SettingsDatabase.Version newest = db.newest();
        long id = db.nextDraft();
        drafts.put(id, new Draft(newest.number(), newest.settings()));
        // Forgotten drafts must not fill the memory. The oldest one goes first.
        if (drafts.size() > MAX_DRAFTS) {
            drafts.remove(drafts.keySet().iterator().next());
        }
        return id;
    }

    private Draft find(long id) {
        Draft d = drafts.get(id);
        if (d == null) {
            throw new Rejected(404, "unknown_draft", "there is no draft " + id);
        }
        return d;
    }

    /**
     * Changes a draft. {@code op} says how: {@code put_backend} (name, addresses with commas), {@code put_route}
     * (prefix, backend, onlyIf), {@code put_customer} (name, plan, perSecond, and expiresAt if the key shall end; 0
     * takes the end away), {@code new_key} (name, keepOldMs), {@code set_switch} (name, on), and
     * {@code remove_backend}, {@code remove_route}, {@code remove_customer}, {@code remove_switch}.
     *
     * @param id     the draft
     * @param change the operation and its fields
     * @return the text of a new customer key, or null. It is shown once and stored nowhere
     * @throws Rejected if the change makes no sense by itself, or if the settings file is full
     */
    public synchronized String change(long id, Map<String, Object> change) {
        Draft d = find(id);
        Settings s = d.settings();
        String key = null;
        String op = text(change, "op");
        String name = text(change, op.endsWith("_route") ? "prefix" : "name");
        switch (op) {
            case "put_backend" -> s = s.withBackend(name, new Backend(name, List.of(text(change, "addresses")
                    .split(","))));
            case "put_route" -> s = s.withRoute(name, new Route(name, text(change, "backend"),
                    change.containsKey("onlyIf") ? text(change, "onlyIf") : ""));
            case "set_switch" -> s = s.withSwitch(name, new FeatureSwitch(name, value(change, "on", Boolean.class)));
            case "put_customer" -> {
                Customer old = s.customer(name);
                // Without the field nothing changes: a new limit must not bring a key back that has ended.
                long expiresAt = change.containsKey("expiresAt") ? end(value(change, "expiresAt", Long.class))
                        : old == null ? 0 : old.key().expiresAt();
                if (old == null) {
                    key = newKey.get();
                }
                String hash = old == null ? Hashing.sha256Hex(key) : old.key().hash();
                s = s.withCustomer(name, new Customer(name, text(change, "plan"),
                        Math.clamp(value(change, "perSecond", Long.class), -1, Integer.MAX_VALUE),
                        new ApiKey(hash, expiresAt), old == null ? null : old.oldKey()));
            }
            case "new_key" -> {
                Customer old = s.customer(name);
                if (old == null) {
                    throw new Rejected(404, "unknown_customer", "there is no customer " + name);
                }
                key = newKey.get();
                long keepMs = value(change, "keepOldMs", Long.class);
                // The old key may stay for some time, but never longer than it would have been good for anyway.
                long now = clock.nowMs();
                long until = now + Math.min(keepMs, 30L * 24 * 3600 * 1000);
                until = old.key().expiresAt() == 0 ? until : Math.min(until, old.key().expiresAt());
                ApiKey before = keepMs <= 0 || until <= now ? null : new ApiKey(old.key().hash(), until);
                s = s.withCustomer(name, new Customer(name, old.plan(), old.perSecond(),
                        new ApiKey(Hashing.sha256Hex(key), 0), before));
            }
            case "remove_backend" -> s = s.withBackend(name, null);
            case "remove_route" -> s = s.withRoute(name, null);
            case "remove_customer" -> s = s.withCustomer(name, null);
            case "remove_switch" -> s = s.withSwitch(name, null);
            default -> throw new Rejected(400, "bad_request", "unknown op " + op);
        }
        // Said at once and not only at the end: the size of the file is a promise to every server.
        for (String problem : Rules.schema(s, layout)) {
            if (problem.contains("has room for")) {
                throw new Rejected(422, "full", problem);
            }
        }
        drafts.put(id, new Draft(d.base(), s));
        return key;
    }

    private static long end(long expiresAt) {
        if (expiresAt != 0 && (expiresAt < 1000 || expiresAt > LAST_END_MS)) {
            throw new Rejected(400, "bad_request", "expiresAt is 0 for never, or milliseconds since 1970, before 2106");
        }
        return expiresAt;
    }

    private static String text(Map<String, Object> change, String field) {
        return value(change, field, String.class);
    }

    private static <T> T value(Map<String, Object> change, String field, Class<T> type) {
        Object v = change.get(field);
        if (!type.isInstance(v)) {
            throw new Rejected(400, "bad_request", "the field " + field + " is missing or of the wrong kind");
        }
        return type.cast(v);
    }

    /**
     * Checks a draft.
     *
     * @param id the draft
     * @return everything that is wrong with it, for people
     */
    public synchronized List<String> problems(long id) {
        return problems(find(id).settings());
    }

    private List<String> problems(Settings s) {
        List<String> out = new ArrayList<>(Rules.schema(s, layout));
        out.addAll(Rules.references(s));
        return out;
    }

    /**
     * Makes a draft real.
     *
     * @param id              the draft
     * @param confirmDeletion the operator knows that a lot is going to disappear
     * @param everywhere      all servers at once instead of the first group
     * @param author          who
     * @param note            why
     * @return number of the new version
     * @throws Rejected if the draft has problems, deletes a lot without saying so, or somebody else was faster
     */
    public synchronized long publish(long id, boolean confirmDeletion, boolean everywhere, String author, String note) {
        Draft d = find(id);
        List<String> problems = problems(d.settings());
        if (!problems.isEmpty()) {
            throw new Rejected(422, "invalid", String.join("; ", problems.subList(0, Math.min(5, problems.size()))));
        }
        String shrunk = db.shrunk(d.settings());
        if (shrunk != null && !confirmDeletion) {
            throw new Rejected(422, "big_deletion", shrunk + "; publish with confirmDeletion if this is right");
        }
        long version = db.commit(d.base(), d.settings(), confirmDeletion && shrunk != null, everywhere, author, note)
                .number();
        drafts.remove(id);
        return version;
    }

    /**
     * Goes back to old content, as a new version for all servers. The number still grows, because
     * no server accepts a smaller one.
     *
     * @param to       the version whose content is wanted
     * @param expected the newest version that the caller has seen
     * @param author   who
     * @return number of the new version
     */
    public synchronized long rollback(long to, long expected, String author) {
        Settings old = db.version(to).settings();
        // Asking for a rollback is a confirmation, even if the old settings have far fewer entries.
        return db.commit(expected, old, db.shrunk(old) != null, true, author, "back to version " + to)
                .number();
    }
}
