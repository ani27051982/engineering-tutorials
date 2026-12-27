package com.tutorials.controlplane.control;

import com.tutorials.controlplane.data.Report;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.support.TimeSource;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;

/**
 * Watches the first group of servers after a publish. If they fail or turn away more requests than
 * the others, the old content comes back as a new version. If all is well for long enough, everybody
 * gets the new one. No reports means no decision: the release stays where it is.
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
     * @param minFailed   fewer failed requests than this are an accident; the same for requests turned away
     * @param worseBy     how much higher each share may be than in the other servers, 0.05 for 5 points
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
    private long watched;
    private Map<String, Report> before = Map.of();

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
        Optional<Long> triedSince = db.tryingOutSince();
        if (triedSince.isEmpty()) {
            return Step.NOTHING_TO_DO;
        }
        long version = db.wanted(Group.FIRST).number();
        List<Report> reports = fleet.reports();
        // A server that has not got the new version yet says nothing about it.
        List<Report> tried = reports.stream().filter(r -> r.group() == Group.FIRST && r.version() == version).toList();
        List<Report> now = reports.stream().filter(r -> r.group() == Group.REST).toList();
        List<Report> since = sinceTheTrial(version, now);
        // A handful of requests proves nothing, so then all that these servers have counted is asked as well. If the
        // two do not agree, the decision has to wait.
        List<Report> others = sum(since, Report::requests) >= rule.minRequests() ? since : now;
        long requests = sum(tried, Report::requests);
        boolean moreFailed = worse(tried, others, Report::failed);
        boolean moreAway = worse(tried, others, Report::away);
        boolean failing = moreFailed && worse(tried, since, Report::failed);
        try {
            if (failing || moreAway && worse(tried, since, Report::away)) {
                long back = service.rollback(db.wanted(Group.REST).number(), version, "rollout");
                audit.add("rollout", "rollback of version " + version, "version " + back + ", because "
                        + sum(tried, failing ? Report::failed : Report::away) + " of " + requests + " requests "
                        + (failing ? "failed" : "were turned away"));
                return Step.ROLLED_BACK;
            }
            if (!moreFailed && !moreAway && requests >= rule.minRequests()
                    && clock.nowMs() - triedSince.get() >= rule.bakeMs()) {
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

    /**
     * What the other servers have counted since this version is tried out. A flood of wrong keys that begins now hits
     * both groups. Against all that the others have answered in weeks, it would look like a fault of the new version.
     */
    private List<Report> sinceTheTrial(long version, List<Report> now) {
        if (watched != version) {
            watched = version;
            before = now.stream().collect(Collectors.toMap(Report::server, r -> r, (a, b) -> b));
        }
        return now.stream().map(r -> since(before.get(r.server()), r)).toList();
    }

    private static Report since(Report then, Report now) {
        // A server that has started again has counted from zero.
        return then == null || then.version() != now.version() || then.requests() > now.requests()
                || then.failed() > now.failed() || then.away() > now.away() ? now
                : new Report(now.server(), now.group(), now.version(), now.requests() - then.requests(),
                        now.failed() - then.failed(), now.away() - then.away(), now.refused(), now.at());
    }

    private boolean worse(List<Report> tried, List<Report> others, ToLongFunction<Report> count) {
        return sum(tried, count) >= rule.minFailed() && share(tried, count) > share(others, count) + rule.worseBy();
    }

    private static long sum(List<Report> reports, ToLongFunction<Report> count) {
        return reports.stream().mapToLong(count).sum();
    }

    private static double share(List<Report> reports, ToLongFunction<Report> count) {
        long requests = sum(reports, Report::requests);
        return requests == 0 ? 0 : (double) sum(reports, count) / requests;
    }
}
