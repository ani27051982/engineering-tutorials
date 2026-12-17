package com.tutorials.eventsourcing.loadtest;

import com.tutorials.eventsourcing.domain.AccountEvent;
import com.tutorials.eventsourcing.domain.BankAccount;
import com.tutorials.eventsourcing.domain.DomainException;
import com.tutorials.eventsourcing.metrics.LatencyHistogram;
import com.tutorials.eventsourcing.projection.AccountSummaryProjection;
import com.tutorials.eventsourcing.snapshot.AccountRepository;
import com.tutorials.eventsourcing.snapshot.SnapshotStore;
import com.tutorials.eventsourcing.store.ConcurrencyException;
import com.tutorials.eventsourcing.store.EventStore;
import com.tutorials.eventsourcing.store.PartitionedEventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import com.tutorials.eventsourcing.subscription.CatchUpSubscription;
import com.tutorials.eventsourcing.subscription.CheckpointStore;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.SplittableRandom;
import java.util.function.Consumer;

/**
 * {@code make load-test}, part (a): a discrete-event simulation on a virtual clock that
 * drives the real write and read paths with a modelled workload.
 *
 * <p>What is real: {@link PartitionedEventStore} (partition routing, expected-version
 * checks, global positions and the publish watermark), {@link AccountRepository} with
 * snapshots, {@link BankAccount}'s decisions, {@link CatchUpSubscription} and
 * {@link AccountSummaryProjection}. What is modelled: time. Each partition is one writer
 * that takes {@code appendBaseMicros + appendPerEventMicros} per append (a durable write);
 * appends to one partition queue behind each other, appends to different partitions run in
 * parallel. A command loads its account ({@code loadMicros}), decides, then queues its
 * append; if another command on the same account appended in between, the real store
 * throws {@link ConcurrencyException} and the command reloads and retries after a jittered
 * exponential backoff, up to {@code maxAttempts} attempts. One projection worker reads the
 * global stream in batches and spends {@code projectionMicrosPerEvent} per event.
 *
 * <p>Measured per configuration: command latency (arrival to durable append, retries
 * included), conflicts, commands that gave up, projection lag in events (sampled), and
 * staleness: how long after an event was published the read model applied it, which is
 * how stale a reader that does not wait can be.
 *
 * <p>Everything is seeded, so every run prints the same numbers on every machine;
 * {@code golden/load_test.json} keeps them.
 *
 * @author Animesh Kumar Dubey
 */
public final class CommandSimulation {

    /**
     * The modelled workload, the same for every configuration.
     *
     * @param ratePerSec           command arrivals per second (Poisson)
     * @param durationMs           arrival window
     * @param accounts             number of accounts
     * @param zipfS                key skew: account of rank r is picked with weight 1/r^s
     * @param withdrawShare        share of withdrawals (the rest are deposits)
     * @param loadMicros           time to load an aggregate (snapshot plus tail) and decide
     * @param appendBaseMicros     fixed cost of one durable append on a partition
     * @param appendPerEventMicros extra cost per event in the append
     * @param rejectMicros         cost of an append the version check rejects (nothing is written)
     * @param maxAttempts          attempts per command before it fails on conflicts
     * @param backoffBaseMicros    first retry delay, doubled per attempt, jitter 50-150%
     * @param snapshotEvery        snapshot interval of the repository
     * @param projectionBatch      events per projection read
     * @param sampleEveryMs        projection-lag sampling interval
     * @param seed                 random seed
     */
    public record Workload(double ratePerSec, int durationMs, int accounts, double zipfS, double withdrawShare,
                           int loadMicros, int appendBaseMicros, int appendPerEventMicros, int rejectMicros, int maxAttempts,
                           int backoffBaseMicros, int snapshotEvery, int projectionBatch, int sampleEveryMs,
                           long seed) {

        /** @return the workload behind the golden file and the README table */
        public static Workload standard() {
            return new Workload(7_000, 10_000, 20_000, 1.1, 0.3, 100, 120, 10, 20, 5, 200, 50, 256, 10, 42L);
        }
    }

    /**
     * One configuration.
     *
     * @param name                     label
     * @param partitions               event store partitions
     * @param projectionMicrosPerEvent projection cost per event
     */
    public record Config(String name, int partitions, int projectionMicrosPerEvent) {
    }

    /**
     * Outcome of one configuration.
     *
     * @param config                  label
     * @param partitions              partitions
     * @param commands                commands that arrived
     * @param ok                      commands whose events were appended
     * @param rejected                commands rejected by a business rule
     * @param failed                  commands that gave up after {@code maxAttempts} conflicts
     * @param conflicts               appends rejected by the expected-version check
     * @param errorRate               failed / commands
     * @param throughputPerSec        ok commands per second of virtual time
     * @param p50Ms                   command latency, median
     * @param p95Ms                   95th percentile
     * @param p99Ms                   99th percentile
     * @param hottestPartitionShare   share of appends on the busiest partition
     * @param busiestUtilization      busy time of the busiest partition / run time
     * @param hotAccountConflictShare share of conflicts on the single hottest account
     * @param maxLagEvents            largest sampled projection lag
     * @param finalLagEvents          projection lag when the last command finished
     * @param stalenessP50Ms          publish-to-projected time, median
     * @param stalenessP99Ms          publish-to-projected time, 99th percentile
     */
    public record Result(String config, int partitions, long commands, long ok, long rejected, long failed,
                         long conflicts, double errorRate, double throughputPerSec, double p50Ms, double p95Ms,
                         double p99Ms, double hottestPartitionShare, double busiestUtilization,
                         double hotAccountConflictShare, long maxLagEvents, long finalLagEvents,
                         double stalenessP50Ms, double stalenessP99Ms) {
    }

    /** @return the configurations of the README table */
    public static List<Config> standardConfigs() {
        return List.of(
                new Config("1 partition", 1, 20),
                new Config("4 partitions", 4, 20),
                new Config("16 partitions", 16, 20),
                new Config("16 partitions, slow projection", 16, 200));
    }

    /** @return the results of every standard configuration with the standard workload */
    public static List<Result> runAll() {
        Workload w = Workload.standard();
        return standardConfigs().stream().map(c -> new CommandSimulation(w, c).run()).toList();
    }

    // ---- the store wrapper that lets the simulation publish at the end of an append ----

    /** Appends with step (1) only; the simulation publishes when the modelled write ends. */
    private static final class DeferredPublish implements EventStore {
        final PartitionedEventStore store;
        PartitionedEventStore.PendingPublish last;

        DeferredPublish(PartitionedEventStore store) {
            this.store = store;
        }

        @Override
        public List<StoredEvent> append(String streamId, long expectedVersion, List<? extends AccountEvent> events) {
            last = store.beginAppend(streamId, expectedVersion, events);
            return last.events();
        }

        @Override
        public List<StoredEvent> readStream(String streamId, long afterVersion) {
            return store.readStream(streamId, afterVersion);
        }

        @Override
        public List<StoredEvent> readAll(long afterPosition) {
            return store.readAll(afterPosition);
        }

        @Override
        public long currentVersion(String streamId) {
            return store.currentVersion(streamId);
        }

        @Override
        public void subscribe(Consumer<StoredEvent> listener) {
            store.subscribe(listener);
        }
    }

    // ---- simulation state ----

    private static final int ARRIVAL = 0;
    private static final int ATTEMPT = 1;
    private static final int APPEND_DONE = 2;
    private static final int PROJECT = 3;
    private static final int SAMPLE = 4;
    private static final int ENQUEUE = 5;

    private record Ev(long at, long seq, int kind, Cmd cmd, int partition) {
    }

    private static final class Cmd {
        final String account;
        final boolean withdraw;
        final long amount;
        final long arrivedAt;
        int attempts;
        BankAccount loaded;
        List<AccountEvent> decided;

        Cmd(String account, boolean withdraw, long amount, long arrivedAt) {
            this.account = account;
            this.withdraw = withdraw;
            this.amount = amount;
            this.arrivedAt = arrivedAt;
        }
    }

    private final Workload w;
    private final Config config;
    private final SplittableRandom random;
    private final double[] zipfCdf;
    private final PriorityQueue<Ev> queue = new PriorityQueue<>((a, b) -> a.at != b.at
            ? Long.compare(a.at, b.at) : Long.compare(a.seq, b.seq));
    private long seq;
    private final PartitionedEventStore store;
    private final DeferredPublish writer;
    private final AccountRepository repository;
    private final AccountSummaryProjection projection;
    private final CatchUpSubscription subscription;
    private final List<ArrayDeque<Cmd>> partitionQueues = new ArrayList<>();
    private final boolean[] partitionBusy;
    private final long[] partitionBusyMicros;
    private final long[] partitionAppends;
    private final LatencyHistogram latency = new LatencyHistogram(1 << 17);
    private final LatencyHistogram staleness = new LatencyHistogram(1 << 18);
    private long[] publishedAt = new long[1 << 17];
    private long commands;
    private long ok;
    private long rejected;
    private long failed;
    private long conflicts;
    private long hotConflicts;
    private long maxLag;
    private long lastCompletion;
    private long setupPosition;
    private long lagAtLastCompletion;
    private final String hotAccount;

    @SuppressWarnings("unchecked")
    private CommandSimulation(Workload w, Config config) {
        this.w = w;
        this.config = config;
        this.random = new SplittableRandom(w.seed());
        this.zipfCdf = new double[w.accounts()];
        double sum = 0;
        for (int r = 0; r < w.accounts(); r++) {
            sum += 1.0 / Math.pow(r + 1, w.zipfS());
            zipfCdf[r] = sum;
        }
        for (int r = 0; r < w.accounts(); r++) {
            zipfCdf[r] /= sum;
        }
        ManualClock clock = new ManualClock(Instant.parse("2026-01-01T00:00:00Z"));
        this.store = new PartitionedEventStore(clock, config.partitions());
        this.writer = new DeferredPublish(store);
        this.repository = new AccountRepository(writer, new SnapshotStore(), w.snapshotEvery());
        this.projection = new AccountSummaryProjection(store);
        this.subscription = new CatchUpSubscription("sim", store, new CheckpointStore(), projection, 1_000, 3);
        for (int p = 0; p < config.partitions(); p++) {
            partitionQueues.add(new ArrayDeque<>());
        }
        this.partitionBusy = new boolean[config.partitions()];
        this.partitionBusyMicros = new long[config.partitions()];
        this.partitionAppends = new long[config.partitions()];
        this.hotAccount = accountId(0);
    }

    private static String accountId(int rank) {
        return String.format("acc-%05d", rank);
    }

    private void schedule(long at, int kind, Cmd cmd, int partition) {
        queue.add(new Ev(at, seq++, kind, cmd, partition));
    }

    /**
     * Runs the configuration to the end.
     *
     * @return the measurements
     */
    public Result run() {
        // Setup, outside the measured window: open every account with a balance.
        for (int r = 0; r < w.accounts(); r++) {
            BankAccount a = repository.load(accountId(r));
            repository.save(a, a.open("owner-" + r));
            writer.last.publish();
            a = repository.load(accountId(r));
            repository.save(a, a.deposit(1_000_000));
            writer.last.publish();
        }
        subscription.catchUp(10_000, 1_000);
        setupPosition = store.headPosition();
        Arrays.fill(partitionAppends, 0);

        long end = w.durationMs() * 1_000L;
        schedule(nextArrivalGap(), ARRIVAL, null, -1);
        schedule(0, PROJECT, null, -1);
        schedule(0, SAMPLE, null, -1);
        while (!queue.isEmpty()) {
            Ev e = queue.poll();
            long now = e.at();
            switch (e.kind()) {
                case ARRIVAL -> {
                    if (now < end) {
                        arrive(now);
                        schedule(now + nextArrivalGap(), ARRIVAL, null, -1);
                    }
                }
                case ATTEMPT -> attempt(now, e.cmd());
                case ENQUEUE -> enqueue(now, e.partition(), e.cmd());
                case APPEND_DONE -> appendDone(now, e.partition(), e.cmd());
                case PROJECT -> project(now, end);
                case SAMPLE -> {
                    maxLag = Math.max(maxLag, store.headPosition() - projection.lastPosition());
                    if (now < end || hasCommandWork()) {
                        schedule(now + w.sampleEveryMs() * 1_000L, SAMPLE, null, -1);
                    }
                }
                default -> throw new IllegalStateException("unknown event kind " + e.kind());
            }
        }
        double runSeconds = Math.max(end, lastCompletion) / 1e6;
        long totalAppends = Arrays.stream(partitionAppends).sum();
        long busiest = Arrays.stream(partitionAppends).max().orElse(0);
        long busiestTime = Arrays.stream(partitionBusyMicros).max().orElse(0);
        return new Result(config.name(), config.partitions(), commands, ok, rejected, failed, conflicts,
                round(failed / (double) commands, 5), round(ok / runSeconds, 1),
                ms(latency.percentileMicros(0.50)), ms(latency.percentileMicros(0.95)),
                ms(latency.percentileMicros(0.99)),
                round(totalAppends == 0 ? 0 : busiest / (double) totalAppends, 4),
                round(busiestTime / (runSeconds * 1e6), 4),
                round(conflicts == 0 ? 0 : hotConflicts / (double) conflicts, 4),
                maxLag, lagAtLastCompletion, ms(staleness.percentileMicros(0.50)), ms(staleness.percentileMicros(0.99)));
    }

    private boolean hasCommandWork() {
        for (int p = 0; p < partitionBusy.length; p++) {
            if (partitionBusy[p] || !partitionQueues.get(p).isEmpty()) {
                return true;
            }
        }
        return queue.stream().anyMatch(ev -> ev.kind() == ATTEMPT || ev.kind() == ENQUEUE || ev.kind() == APPEND_DONE);
    }

    private long nextArrivalGap() {
        return Math.max(1, Math.round(-Math.log(1 - random.nextDouble()) / w.ratePerSec() * 1e6));
    }

    private int pickRank() {
        int i = Arrays.binarySearch(zipfCdf, random.nextDouble());
        return Math.min(i >= 0 ? i : -i - 1, w.accounts() - 1);
    }

    private void arrive(long now) {
        commands++;
        boolean withdraw = random.nextDouble() < w.withdrawShare();
        long amount = withdraw ? 100 + random.nextInt(4_901) : 100 + random.nextInt(9_901);
        Cmd cmd = new Cmd(accountId(pickRank()), withdraw, amount, now);
        attempt(now, cmd);
    }

    /** Load the aggregate and decide now; the append is queued after {@code loadMicros}. */
    private void attempt(long now, Cmd cmd) {
        cmd.attempts++;
        BankAccount account = repository.load(cmd.account);
        try {
            cmd.decided = cmd.withdraw ? account.withdraw(cmd.amount) : account.deposit(cmd.amount);
        } catch (DomainException e) {
            rejected++;
            return;
        }
        cmd.loaded = account;
        // The decision is ready after loadMicros: then the append joins its partition's queue.
        schedule(now + w.loadMicros(), ENQUEUE, cmd, store.partitionOf(cmd.account));
    }

    private void enqueue(long now, int p, Cmd cmd) {
        partitionQueues.get(p).add(cmd);
        if (!partitionBusy[p]) {
            startNext(now, p);
        }
    }

    /** The durable write finished: publish the events to the global stream and free the partition. */
    private void appendDone(long now, int p, Cmd cmd) {
        PartitionedEventStore.PendingPublish done = pending.remove(cmd);
        if (done != null) {
            for (StoredEvent e : done.publish()) {
                recordPublish(e.globalPosition(), now);
            }
            ok++;
            latency.record(now - cmd.arrivedAt);
            lastCompletion = Math.max(lastCompletion, now);
            lagAtLastCompletion = store.headPosition() - projection.lastPosition();
        }
        partitionBusy[p] = false;
        if (!partitionQueues.get(p).isEmpty()) {
            startNext(now, p);
        }
    }

    private final Map<Cmd, PartitionedEventStore.PendingPublish> pending = new IdentityHashMap<>();

    /** The partition takes the next queued append: the real expected-version check runs now. */
    private void startNext(long now, int p) {
        Cmd cmd = partitionQueues.get(p).poll();
        partitionBusy[p] = true;
        long cost = w.appendBaseMicros() + (long) w.appendPerEventMicros() * cmd.decided.size();
        try {
            repository.save(cmd.loaded, cmd.decided);
            pending.put(cmd, writer.last);
            partitionAppends[p]++;
        } catch (ConcurrencyException conflict) {
            cost = w.rejectMicros();
            conflicts++;
            if (cmd.account.equals(hotAccount)) {
                hotConflicts++;
            }
            if (cmd.attempts >= w.maxAttempts()) {
                failed++;
            } else {
                long backoff = (long) (w.backoffBaseMicros() * (1L << (cmd.attempts - 1))
                        * (0.5 + random.nextDouble()));
                schedule(now + cost + backoff, ATTEMPT, cmd, -1);
            }
        }
        partitionBusyMicros[p] += cost;
        schedule(now + cost, APPEND_DONE, cmd, p);
    }

    private void recordPublish(long position, long now) {
        int i = (int) (position - setupPosition);
        if (i >= publishedAt.length) {
            publishedAt = Arrays.copyOf(publishedAt, Math.max(publishedAt.length * 2, i + 1));
        }
        publishedAt[i] = now;
    }

    /** The projection worker: read a batch up to the watermark, pay for it, come back. */
    private void project(long now, long end) {
        long before = projection.lastPosition();
        int n = subscription.poll(w.projectionBatch());
        long per = config.projectionMicrosPerEvent();
        for (int i = 0; i < n; i++) {
            long position = before + i + 1;
            long appliedAt = now + (i + 1) * per;
            staleness.record(Math.max(0, appliedAt - publishedAt[(int) (position - setupPosition)]));
        }
        boolean more = now < end || hasCommandWork() || projection.lastPosition() < store.headPosition();
        if (more) {
            schedule(n > 0 ? now + n * per : now + 1_000, PROJECT, null, -1);
        }
    }

    private static double ms(long micros) {
        return round(micros / 1000.0, 3);
    }

    private static double round(double v, int digits) {
        double f = Math.pow(10, digits);
        return Math.round(v * f) / f;
    }

    /**
     * Runs one configuration.
     *
     * @param w      workload
     * @param config configuration
     * @return the result
     */
    public static Result run(Workload w, Config config) {
        return new CommandSimulation(w, config).run();
    }

    /** @return the accounts in rank order of the given workload (rank 0 is the hottest) */
    static List<String> accounts(Workload w) {
        List<String> out = new ArrayList<>();
        for (int r = 0; r < w.accounts(); r++) {
            out.add(accountId(r));
        }
        return out;
    }
}
