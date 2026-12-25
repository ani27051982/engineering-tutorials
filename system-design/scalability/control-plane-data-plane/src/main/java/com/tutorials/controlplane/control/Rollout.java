package com.tutorials.controlplane.control;

import com.tutorials.controlplane.data.Report;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.support.TimeSource;
import java.util.List;
import java.util.Optional;

/**
 * Watches the first group of servers after a publish. If they fail more requests than the others,
 * the old content comes back as a new version. If all is well for long enough, everybody gets the
 * new one. No reports means no decision: the release stays where it is.
 *
 * @author Animesh Kumar Dubey
 */
public final class Rollout {

    /** What a look at the servers led to. */
    public enum Step {
        /** No version is being tried out. */
        NOTHING_TO_DO,
        /** Too early, or not enough requests to judge. */
        WAITING,
        /** All servers get it now. */
        PROMOTED,
        /** The old settings are back. */
        ROLLED_BACK
    }

    /**
     * How to judge.
     *
     * @param bakeMs      how long the first group is watched at least
     * @param minRequests how many requests it must have served by then
     * @param minFailed   fewer failed requests than this are an accident
     * @param worseBy     how much higher the failed share may be than in the other servers, 0.05 for 5 points
     */
    public record Rule(long bakeMs, long minRequests, long minFailed, double worseBy) {

        /** @return two minutes, 100 requests, 5 failed ones, 5 points */
        public static Rule standard() {
            return new Rule(120_000, 100, 5, 0.05);
        }
    }

    private final SettingsDatabase db;
    private final SettingsService service;
    private final Fleet fleet;
    private final AuditLog audit;
    private final TimeSource clock;
    private final Rule rule;

    /**
     * Creates the controller.
     *
     * @param db      knows what is being tried out
     * @param service does the rollback
     * @param fleet   the reports of the servers
     * @param audit   gets a line for each decision
     * @param clock   measures the time in the first group
     * @param rule    how to judge
     */
    public Rollout(SettingsDatabase db, SettingsService service, Fleet fleet, AuditLog audit, TimeSource clock,
                   Rule rule) {
        this.db = db;
        this.service = service;
        this.fleet = fleet;
        this.audit = audit;
        this.clock = clock;
        this.rule = rule;
    }

    /**
     * Looks once.
     *
     * @return what was done
     */
    public Step step() {
        Optional<Long> since = db.tryingOutSince();
        if (since.isEmpty()) {
            return Step.NOTHING_TO_DO;
        }
        long version = db.wanted(Group.FIRST).number();
        List<Report> reports = fleet.reports();
        // A server that has not got the new version yet says nothing about it.
        List<Report> tried = reports.stream().filter(r -> r.group() == Group.FIRST && r.version() == version).toList();
        List<Report> others = reports.stream().filter(r -> r.group() == Group.REST).toList();
        long failed = tried.stream().mapToLong(Report::failed).sum();
        long requests = tried.stream().mapToLong(Report::requests).sum();
        try {
            if (failed >= rule.minFailed() && share(tried) > share(others) + rule.worseBy()) {
                long back = service.rollback(db.wanted(Group.REST).number(), version, "rollout");
                audit.add("rollout", "rollback of version " + version, "version " + back + ", because " + failed
                        + " of " + requests + " requests failed");
                return Step.ROLLED_BACK;
            }
            if (requests >= rule.minRequests() && clock.nowMs() - since.get() >= rule.bakeMs()) {
                db.promote(version);
                audit.add("rollout", "version " + version + " for all servers", "ok");
                return Step.PROMOTED;
            }
        } catch (Rejected e) {
            // An operator was faster. Look again in the next round.
            audit.add("rollout", "version " + version, e.reason());
        }
        return Step.WAITING;
    }

    private static double share(List<Report> reports) {
        long requests = reports.stream().mapToLong(Report::requests).sum();
        return requests == 0 ? 0 : (double) reports.stream().mapToLong(Report::failed).sum() / requests;
    }
}
