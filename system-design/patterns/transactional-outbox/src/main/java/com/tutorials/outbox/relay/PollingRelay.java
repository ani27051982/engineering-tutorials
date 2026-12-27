package com.tutorials.outbox.relay;

import com.tutorials.outbox.broker.Message;
import com.tutorials.outbox.broker.MessageBroker;
import com.tutorials.outbox.broker.PublishException;
import com.tutorials.outbox.outbox.Outbox;
import com.tutorials.outbox.outbox.OutboxEvent;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.store.SimulatedCrashException;
import com.tutorials.outbox.store.Transaction;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * The polling publisher. Each poll of a partition is three steps, and several relay
 * instances can run them at once on the same partitions:
 *
 * <ol>
 *   <li><b>Claim</b> (one short transaction): scan the partition in id order, take a row lock
 *       on up to {@code batchSize} claimable rows without waiting for rows another relay is
 *       claiming right now ({@code FOR UPDATE SKIP LOCKED}), and write a claim (relay id,
 *       token, lease end) on each.</li>
 *   <li><b>Publish</b> (no transaction open): send the claimed events in id order; stop at
 *       the first retryable failure.</li>
 *   <li><b>Complete</b> (one short transaction): mark published rows {@code SENT} only if the
 *       row still carries this claim's token (fencing), schedule a jittered retry for the
 *       failed row, move refused rows to the dead letter table, release the rest.</li>
 * </ol>
 *
 * <p><b>Order per aggregate.</b> A row is claimed only if every earlier pending row of the
 * same aggregate in this partition is claimable too: as soon as the scan meets a row it
 * cannot take (locked, leased by another relay, or backing off), it blocks that aggregate
 * for the rest of the scan. So two relays never hold events of one aggregate at once, and
 * event n+1 is never published before event n was acknowledged. Plain SKIP LOCKED without
 * this rule reorders events (see the regression tests).
 *
 * <p><b>At least once.</b> A relay that crashes or pauses after publishing but before
 * completing leaves its rows claimed; when the lease runs out another relay publishes them
 * again. That duplicate is the price of never losing an event; the consumer's inbox turns
 * it into an exactly-once effect.
 *
 * @author Animesh Kumar Dubey
 */
public final class PollingRelay {

    /**
     * Rows claimed by one claim query.
     *
     * @param partition   the partition
     * @param token       the claim token (null if nothing was claimed)
     * @param events      claimed rows in id order
     * @param rowsScanned rows the claim query visited
     * @param paused      true if the partition is backing off and no query ran
     */
    public record Claim(int partition, String token, List<OutboxEvent> events, int rowsScanned, boolean paused) {

        /** @return true if nothing was claimed */
        public boolean isEmpty() {
            return events.isEmpty();
        }
    }

    /**
     * Outcome of publishing a claim.
     *
     * @param claim     the claim
     * @param published events the broker acknowledged
     * @param refused   event id to error, for events the broker refused for good
     * @param failed    the event whose publish failed with a retryable error, or null
     * @param failure   that error, or null
     */
    public record Published(Claim claim, List<OutboxEvent> published, Map<String, String> refused, OutboxEvent failed,
                            String failure) {
    }

    /**
     * Outcome of completing a claim.
     *
     * @param markedSent   rows marked sent
     * @param fenced       rows whose claim had moved to another relay (our publish was a duplicate)
     * @param retried      rows scheduled for a retry
     * @param deadLettered rows moved to the dead letter table
     * @param released     rows released untried
     */
    public record Completion(int markedSent, int fenced, int retried, int deadLettered, int released) {
    }

    private final String relayId;
    private final Outbox outbox;
    private final Database db;
    private final MessageBroker broker;
    private final RelayConfig config;
    private final Random random;
    private final PublishObserver observer;
    private final Map<Integer, Long> pausedUntil = new LinkedHashMap<>();
    private final Map<Integer, Integer> consecutiveFailures = new LinkedHashMap<>();
    private long claims;
    private boolean crashed;
    private boolean crashAfterPublish;
    private long polls;
    private long emptyPolls;
    private long claimed;
    private long published;
    private long publishFailures;
    private long fencedRows;
    private long deadLettered;

    /**
     * Creates a relay.
     *
     * @param relayId  unique relay id
     * @param outbox   the outbox
     * @param broker   where to publish
     * @param config   tuning
     * @param seed     seed for the back-off jitter
     * @param observer told about every acknowledged publish
     */
    public PollingRelay(String relayId, Outbox outbox, MessageBroker broker, RelayConfig config, long seed,
                        PublishObserver observer) {
        this.relayId = relayId;
        this.outbox = outbox;
        this.db = outbox.db();
        this.broker = broker;
        this.config = config;
        this.random = new Random(seed);
        this.observer = observer;
    }

    /** @return the relay id */
    public String id() {
        return relayId;
    }

    // ------------------------------------------------------------------ step 1

    /**
     * Claims up to {@code batchSize} rows of one partition.
     *
     * @param partition the partition
     * @return the claim (empty if nothing was claimable or the partition is backing off)
     */
    public synchronized Claim claim(int partition) {
        ensureUp();
        long now = db.clock().millis();
        if (pausedUntil.getOrDefault(partition, 0L) > now) {
            return new Claim(partition, null, List.of(), 0, true);
        }
        polls++;
        Transaction tx = db.begin();
        try {
            List<OutboxEvent> batch = new ArrayList<>();
            Set<String> blocked = new HashSet<>();
            int scanned = tx.scan(Outbox.TABLE, Outbox.from(partition), Outbox.to(partition), (key, value, locked) -> {
                OutboxEvent ev = (OutboxEvent) value;
                if (ev.status() != OutboxEvent.Status.PENDING || blocked.contains(ev.aggregateId())) {
                    return true;
                }
                if (locked || !ev.claimable(now) || !tx.tryLock(Outbox.TABLE, key)) {
                    if (config.orderPerAggregate()) {
                        blocked.add(ev.aggregateId()); // keep this aggregate's later events in place
                    }
                    return true;
                }
                batch.add(ev);
                return batch.size() < config.batchSize();
            });
            if (batch.isEmpty()) {
                emptyPolls++;
                return new Claim(partition, null, List.of(), scanned, false);
            }
            String token = relayId + "#" + (++claims);
            List<OutboxEvent> mine = new ArrayList<>();
            for (OutboxEvent ev : batch) {
                OutboxEvent c = ev.claimed(relayId, token, now + config.leaseMs());
                tx.put(Outbox.TABLE, Outbox.key(partition, ev.id()), c);
                mine.add(c);
            }
            tx.commit();
            claimed += mine.size();
            return new Claim(partition, token, List.copyOf(mine), scanned, false);
        } finally {
            tx.abort();
        }
    }

    // ------------------------------------------------------------------ step 2

    /**
     * Publishes a claim's events in order.
     *
     * @param claim the claim
     * @return what the broker acknowledged, refused, or failed on
     */
    public synchronized Published publish(Claim claim) {
        ensureUp();
        List<OutboxEvent> ok = new ArrayList<>();
        Map<String, String> refused = new LinkedHashMap<>();
        Set<String> blocked = new HashSet<>();
        for (OutboxEvent ev : claim.events()) {
            if (blocked.contains(ev.aggregateId())) {
                continue; // an earlier event of this aggregate was refused: keep the order
            }
            try {
                Message stored = broker.publish(Message.of(ev.eventId(), ev.aggregateId(), ev.aggregateSeq(), ev.type(),
                        ev.payload(), ev.createdAtMs(), relayId));
                ok.add(ev);
                published++;
                observer.published(stored);
            } catch (PublishException e) {
                if (!e.retryable()) {
                    refused.put(ev.eventId(), e.getMessage());
                    blocked.add(ev.aggregateId());
                    continue;
                }
                publishFailures++;
                return new Published(claim, List.copyOf(ok), refused, ev, e.getMessage());
            }
        }
        return new Published(claim, List.copyOf(ok), refused, null, null);
    }

    // ------------------------------------------------------------------ step 3

    /**
     * Records the outcome in the outbox, fenced by the claim token.
     *
     * @param result what {@link #publish} returned
     * @return counts
     */
    public synchronized Completion complete(Published result) {
        ensureUp();
        if (crashAfterPublish) {
            crashAfterPublish = false;
            crashed = true;
            throw new SimulatedCrashException(relayId + " after publishing, before marking rows sent");
        }
        Claim claim = result.claim();
        long now = db.clock().millis();
        int partition = claim.partition();
        if (result.failed() != null) {
            int n = consecutiveFailures.merge(partition, 1, Integer::sum);
            pausedUntil.put(partition, now + config.backoff().delayMs(n, random));
        } else {
            consecutiveFailures.remove(partition);
            pausedUntil.remove(partition);
        }
        Set<String> ok = new HashSet<>();
        result.published().forEach(e -> ok.add(e.eventId()));
        int sent = 0;
        int fenced = 0;
        int retried = 0;
        int dead = 0;
        int released = 0;
        Transaction tx = db.begin();
        try {
            for (OutboxEvent ev : claim.events()) {
                String key = Outbox.key(partition, ev.id());
                // Lock the row before checking the token, so check and write are one step (as in
                // UPDATE ... WHERE claim_token = ?). Only a relay that is claiming the row this
                // very moment can hold the lock: then our lease is over and the row is theirs.
                if (!tx.tryLock(Outbox.TABLE, key)) {
                    if (ok.contains(ev.eventId())) {
                        fenced++;
                    }
                    continue;
                }
                OutboxEvent current = (OutboxEvent) tx.get(Outbox.TABLE, key);
                if (current == null || !claim.token().equals(current.claimToken())
                        || current.status() != OutboxEvent.Status.PENDING) {
                    if (ok.contains(ev.eventId())) {
                        fenced++; // another relay owns this row now; our publish was a duplicate
                    }
                    continue;
                }
                if (ok.contains(ev.eventId())) {
                    tx.put(Outbox.TABLE, key, current.sent(now));
                    sent++;
                } else if (result.refused().containsKey(ev.eventId())) {
                    outbox.deadLetter(tx, current, result.refused().get(ev.eventId()), now);
                    dead++;
                } else if (result.failed() != null && result.failed().eventId().equals(ev.eventId())) {
                    long delay = config.backoff().delayMs(current.attempts() + 1, random);
                    tx.put(Outbox.TABLE, key, current.failedAttempt(now + delay));
                    retried++;
                } else {
                    tx.put(Outbox.TABLE, key, current.released());
                    released++;
                }
            }
            tx.commit();
        } finally {
            tx.abort();
        }
        fencedRows += fenced;
        deadLettered += dead;
        return new Completion(sent, fenced, retried, dead, released);
    }

    /**
     * Claim, publish and complete one partition.
     *
     * @param partition the partition
     * @return the completion (all zero if nothing was claimed)
     */
    public Completion pollOnce(int partition) {
        Claim c = claim(partition);
        if (c.isEmpty()) {
            return new Completion(0, 0, 0, 0, 0);
        }
        return complete(publish(c));
    }

    /**
     * Polls each partition once.
     *
     * @param partitions the partitions to poll (the ones this relay owns)
     * @return rows marked sent
     */
    public int pollAll(List<Integer> partitions) {
        int sent = 0;
        for (int p : partitions) {
            sent += pollOnce(p).markedSent();
        }
        return sent;
    }

    // ------------------------------------------------------------------ faults and stats

    /** Arms a crash: the next {@link #complete} throws and the relay stays down. */
    public synchronized void crashAfterNextPublish() {
        crashAfterPublish = true;
    }

    /** Crashes the relay now (its claims stay until their leases expire). */
    public synchronized void crash() {
        crashed = true;
    }

    /** Restarts a crashed relay (in-memory back-off state is lost, as in a real restart). */
    public synchronized void restart() {
        crashed = false;
        crashAfterPublish = false;
        pausedUntil.clear();
        consecutiveFailures.clear();
    }

    /** @return true while crashed */
    public synchronized boolean isCrashed() {
        return crashed;
    }

    /** @return counters for {@code /outbox/stats} and the tests */
    public synchronized Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("relay", relayId);
        m.put("crashed", crashed);
        m.put("polls", polls);
        m.put("emptyPolls", emptyPolls);
        m.put("claimed", claimed);
        m.put("published", published);
        m.put("publishFailures", publishFailures);
        m.put("fencedRows", fencedRows);
        m.put("deadLettered", deadLettered);
        return m;
    }

    /** @return claim queries run */
    public synchronized long polls() {
        return polls;
    }

    /** @return events acknowledged by the broker */
    public synchronized long published() {
        return published;
    }

    private void ensureUp() {
        if (crashed) {
            throw new SimulatedCrashException(relayId + " is down");
        }
    }
}
