package com.tutorials.eventsourcing;

import com.tutorials.eventsourcing.command.CommandHandler;
import com.tutorials.eventsourcing.http.BankHttpServer;
import com.tutorials.eventsourcing.projection.AccountSummaryProjection;
import com.tutorials.eventsourcing.snapshot.AccountRepository;
import com.tutorials.eventsourcing.snapshot.SnapshotStore;
import com.tutorials.eventsourcing.store.InMemoryEventStore;
import java.io.IOException;
import java.time.Clock;

/**
 * Composition root: wires the five examples into one running system.
 *
 * <pre>
 *   HTTP command  -> CommandHandler -> AccountRepository (snapshots) -> InMemoryEventStore
 *                                                                          |  subscribe
 *   HTTP query   <-  AccountSummaryProjection  <---------------------------+
 * </pre>
 *
 * @param store      the event store (write side, source of truth)
 * @param snapshots  snapshot cache
 * @param repository loads/saves aggregates
 * @param commands   command handler
 * @param projection read model
 *
 * @author Animesh Kumar Dubey
 */
public record BankApplication(InMemoryEventStore store, SnapshotStore snapshots, AccountRepository repository,
                              CommandHandler commands, AccountSummaryProjection projection) {

    /**
     * Builds the whole system in memory.
     *
     * @param clock         time source for event timestamps
     * @param snapshotEvery snapshot interval in events (0 disables snapshots)
     * @return the wired application
     */
    public static BankApplication create(Clock clock, int snapshotEvery) {
        InMemoryEventStore store = new InMemoryEventStore(clock);
        SnapshotStore snapshots = new SnapshotStore();
        AccountRepository repository = new AccountRepository(store, snapshots, snapshotEvery);
        AccountSummaryProjection projection = new AccountSummaryProjection(store);
        store.subscribe(projection);
        return new BankApplication(store, snapshots, repository, new CommandHandler(repository, 5), projection);
    }

    /**
     * Creates an HTTP server for this application (not started).
     *
     * @param port port on 127.0.0.1, 0 for any free port
     * @return the server
     * @throws IOException if the port cannot be bound
     */
    public BankHttpServer httpServer(int port) throws IOException {
        return new BankHttpServer(port, commands, projection, store);
    }

    /**
     * Runs the API on port 8082 until the process is stopped.
     *
     * @param args ignored
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        BankHttpServer server = create(Clock.systemUTC(), 10).httpServer(8082);
        server.start();
        System.out.println("bank API on http://127.0.0.1:8082/accounts (Ctrl-C to stop)");
    }
}
