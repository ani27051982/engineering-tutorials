package com.tutorials.eventsourcing;

import com.tutorials.eventsourcing.command.CommandHandler;
import com.tutorials.eventsourcing.http.BankHttpServer;
import com.tutorials.eventsourcing.metrics.Metrics;
import com.tutorials.eventsourcing.projection.AccountSummaryProjection;
import com.tutorials.eventsourcing.projection.ProjectionRebuild;
import com.tutorials.eventsourcing.projection.SwitchableReadModel;
import com.tutorials.eventsourcing.snapshot.AccountRepository;
import com.tutorials.eventsourcing.snapshot.SnapshotStore;
import com.tutorials.eventsourcing.store.PartitionedEventStore;
import com.tutorials.eventsourcing.subscription.CatchUpSubscription;
import com.tutorials.eventsourcing.subscription.CheckpointStore;
import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/**
 * The same bank, wired the way it runs at scale: a {@link PartitionedEventStore} and an
 * <b>asynchronous</b> read model fed by a {@link CatchUpSubscription} on a background
 * worker, so queries are eventually consistent and clients that need their own write use
 * read-your-writes ({@code GET /accounts/{id}?minPosition=...}).
 *
 * <pre>
 *   HTTP command -> CommandHandler -> AccountRepository -> PartitionedEventStore (N partitions)
 *                                                                  | global stream, watermark
 *   worker thread: CatchUpSubscription (checkpoint every 100) -----+
 *                     -> SwitchableReadModel -> AccountSummaryProjection
 *   HTTP query   <-  SwitchableReadModel (optionally waits for minPosition)
 * </pre>
 *
 * <p>Without {@link #startWorker()} nothing moves the read model, which is how tests show
 * a stale read deterministically; {@link #pumpProjection(int)} moves it by hand.
 *
 * @author Animesh Kumar Dubey
 */
public final class ScaledBankApplication implements AutoCloseable {

    /** Checkpoint name of the read model's subscription. */
    public static final String SUBSCRIPTION = "account-summary";

    private final PartitionedEventStore store;
    private final SnapshotStore snapshots;
    private final AccountRepository repository;
    private final CommandHandler commands;
    private final SwitchableReadModel readModel;
    private final CheckpointStore checkpoints = new CheckpointStore();
    private final CatchUpSubscription subscription;
    private final Metrics metrics = new Metrics();
    private final Clock clock;
    private volatile Thread worker;
    private volatile boolean running;

    private ScaledBankApplication(Clock clock, int snapshotEvery, int partitions) {
        this.clock = clock;
        this.store = new PartitionedEventStore(clock, partitions);
        this.snapshots = new SnapshotStore();
        this.repository = new AccountRepository(store, snapshots, snapshotEvery);
        this.commands = new CommandHandler(repository, 5);
        this.readModel = new SwitchableReadModel(new AccountSummaryProjection(store));
        this.subscription = new CatchUpSubscription(SUBSCRIPTION, store, checkpoints, readModel, 100, 3,
                readModel::skip);
        // Wake the worker as soon as an event is published instead of polling in a tight loop.
        store.subscribe(e -> {
            Thread w = worker;
            if (w != null) {
                LockSupport.unpark(w);
            }
        });
        metrics.gauge("es_partition_events", "Events stored per partition (skew shows here)", () -> {
            long[] perPartition = store.eventsPerPartition();
            List<Metrics.Sample> samples = new ArrayList<>();
            for (int p = 0; p < perPartition.length; p++) {
                samples.add(new Metrics.Sample(Map.of("partition", Integer.toString(p)), perPartition[p]));
            }
            return samples;
        });
        metrics.gauge("es_store_conflicts", "Appends rejected by the expected-version check", () -> store.conflicts());
        metrics.gauge("es_subscription_parked_events", "Events the read model gave up on (dead letters)",
                () -> subscription.parked().size());
        metrics.gauge("es_read_model_generation", "Read model generation (1 plus one per rebuild switch)",
                () -> readModel.generation());
    }

    /**
     * Builds the application. The worker is not started.
     *
     * @param clock         time source for event timestamps
     * @param snapshotEvery snapshot interval in events (0 disables snapshots)
     * @param partitions    event store partitions
     * @return the application
     */
    public static ScaledBankApplication create(Clock clock, int snapshotEvery, int partitions) {
        return new ScaledBankApplication(clock, snapshotEvery, partitions);
    }

    /**
     * Moves the read model forward by at most {@code maxEvents} events.
     *
     * @param maxEvents batch size
     * @return events applied
     */
    public synchronized int pumpProjection(int maxEvents) {
        return subscription.poll(maxEvents);
    }

    /** Starts the background worker that keeps the read model following the store. */
    public synchronized void startWorker() {
        if (worker != null) {
            return;
        }
        running = true;
        Thread t = new Thread(() -> {
            while (running) {
                if (pumpProjection(500) == 0) {
                    LockSupport.parkNanos(1_000_000); // idle: wait for an unpark or 1 ms
                }
            }
            synchronized (this) {
                subscription.checkpointNow();
            }
        }, "projection-worker");
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    /** Stops the worker (it saves a final checkpoint). */
    public void stopWorker() {
        Thread t = worker;
        if (t == null) {
            return;
        }
        running = false;
        LockSupport.unpark(t);
        try {
            t.join(5_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        worker = null;
    }

    /**
     * Rebuilds the read model from history into a new projection and switches to it,
     * while commands and the worker keep running.
     *
     * @param batchSize events per replay batch
     * @return what the rebuild did
     */
    public ProjectionRebuild.Result rebuildReadModel(int batchSize) {
        return ProjectionRebuild.run(store, readModel, batchSize, batchSize, () -> { });
    }

    /**
     * Creates the HTTP server (not started), sharing this application's metrics.
     *
     * @param port port on 127.0.0.1, 0 for any free port
     * @param log  receives one JSON line per request
     * @return the server
     * @throws IOException if the port cannot be bound
     */
    public BankHttpServer httpServer(int port, Consumer<String> log) throws IOException {
        return new BankHttpServer(port, commands, readModel, store, metrics, log, clock);
    }

    /** @return the partitioned event store */
    public PartitionedEventStore store() {
        return store;
    }

    /** @return the command handler */
    public CommandHandler commands() {
        return commands;
    }

    /** @return the read model queries are served from */
    public SwitchableReadModel readModel() {
        return readModel;
    }

    /** @return the read model's subscription */
    public CatchUpSubscription subscription() {
        return subscription;
    }

    /** @return the checkpoint store */
    public CheckpointStore checkpoints() {
        return checkpoints;
    }

    /** @return the metrics registry */
    public Metrics metrics() {
        return metrics;
    }

    /** @return the snapshot store */
    public SnapshotStore snapshots() {
        return snapshots;
    }

    @Override
    public void close() {
        stopWorker();
    }
}
