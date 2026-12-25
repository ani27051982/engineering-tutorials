package com.tutorials.controlplane.control;

import com.tutorials.controlplane.settings.FileChecks;
import com.tutorials.controlplane.settings.SigningKey;
import com.tutorials.controlplane.store.ObjectStore;
import com.tutorials.controlplane.support.StepHook;
import com.tutorials.controlplane.support.TimeSource;
import java.util.List;
import java.util.function.Supplier;

/**
 * The admin system without its ports and threads: the admin gateway, the settings service, two
 * publishers of which one works, and the rollout controller. It can be thrown away and built
 * again on the same database, which is what a restart is.
 *
 * @author Animesh Kumar Dubey
 */
public final class ControlPlane {

    private final AdminGateway admin;
    private final Rollout rollout;
    private final List<Publisher> publishers;

    /**
     * What it is made of.
     *
     * @param db      the settings database
     * @param store   the object store, with the right to write settings
     * @param checks  tells the layout of the files
     * @param key     signs the settings files
     * @param tokens  checks the logins of the operators
     * @param clock   the clock of the admin servers
     * @param newKey  makes the text of new customer keys
     * @param rule    how the rollout controller judges
     * @param leaseMs how long a publisher keeps the lease, some cycles
     */
    public record Parts(SettingsDatabase db, ObjectStore store, FileChecks checks, SigningKey key,
                        AdminTokens tokens, TimeSource clock, Supplier<String> newKey, Rollout.Rule rule,
                        long leaseMs) {
    }

    /**
     * Starts the parts.
     *
     * @param parts what it is made of
     * @param start a text that no earlier start has used; it becomes a part of the names of the publishers
     */
    public ControlPlane(Parts parts, String start) {
        AuditLog audit = new AuditLog(parts.clock());
        SettingsService service = new SettingsService(parts.db(), parts.checks().layout(), parts.newKey(),
                parts.clock());
        Fleet fleet = new Fleet(parts.store());
        admin = new AdminGateway(parts.tokens(), parts.db(), service, fleet, audit, parts.clock());
        rollout = new Rollout(parts.db(), service, fleet, audit, parts.clock(), parts.rule());
        publishers = List.of(publisher(parts, "publisher-1/" + start), publisher(parts, "publisher-2/" + start));
    }

    private static Publisher publisher(Parts p, String name) {
        return new Publisher(name, p.db(), p.store(), p.checks().layout(), p.key(), p.clock(), p.leaseMs(),
                StepHook.none());
    }

    /**
     * One round of everything that works by itself.
     *
     * @return what the first publisher that had the lease has achieved
     */
    public Publisher.Outcome round() {
        Publisher.Outcome out = Publisher.Outcome.STANDBY;
        for (Publisher p : publishers) {
            Publisher.Outcome one = p.cycle();
            out = one == Publisher.Outcome.STANDBY ? out : one;
        }
        rollout.step();
        return out;
    }

    /** @return the door for operators */
    public AdminGateway admin() {
        return admin;
    }

    /** @return both publishers */
    public List<Publisher> publishers() {
        return publishers;
    }
}
