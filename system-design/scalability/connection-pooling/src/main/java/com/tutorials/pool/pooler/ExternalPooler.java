// Author: Animesh Kumar Dubey
package com.tutorials.pool.pooler;

import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.db.DatabaseServer;
import com.tutorials.pool.pool.ConnectionPool;
import com.tutorials.pool.pool.Lease;
import com.tutorials.pool.pool.PoolConfig;
import com.tutorials.pool.wire.Backend;
import com.tutorials.pool.wire.Conn;
import com.tutorials.pool.wire.Query;
import com.tutorials.pool.wire.QueryResult;
import java.util.function.Consumer;

/**
 * An external connection pooler in the style of PgBouncer, between many application
 * instances and one database.
 *
 * <p>Clients connect to the pooler as if it were the database. Client connections are
 * cheap (a few kB in the pooler, no database session). The pooler keeps a small pool of
 * real database sessions ({@code serverPoolSize}) and lends one out per unit of work:
 *
 * <ul>
 *   <li><b>TRANSACTION mode</b>: a server session is lent for one statement (one
 *       transaction here) and returned right after. A thousand client connections share a
 *       few dozen sessions. Anything that lives in the session breaks: a {@code SET} lands
 *       on whichever session ran it (and leaks to the next client of that session), and a
 *       statement prepared on one session is unknown on the next. With
 *       {@code trackPreparedStatements} the pooler remembers each client's prepared
 *       statements and prepares them again on whatever session runs the {@code EXECUTE}
 *       (newer PgBouncer versions do something similar at the protocol level).</li>
 *   <li><b>SESSION mode</b>: a server session is pinned to the client connection until it
 *       closes. Everything works, and nothing is multiplexed: you need as many sessions as
 *       client connections.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ExternalPooler implements Backend {

    /** Pooling mode. */
    public enum Mode {
        /** Lend a server session per transaction. */
        TRANSACTION,
        /** Pin a server session to each client connection. */
        SESSION
    }

    private final Scheduler s;
    private final String name;
    private final Mode mode;
    private final ConnectionPool servers;
    private final long hopMicros;
    private final int maxClientConnections;
    private final boolean trackPrepared;
    private int clients;
    private int peakClients;
    private long refusedClients;
    private long statements;
    private long rePrepares;
    private long nextId;

    /**
     * @param db                   the database
     * @param name                 pooler name
     * @param mode                 transaction or session pooling
     * @param serverPoolSize       database sessions the pooler keeps
     * @param maxClientConnections client connections accepted
     * @param hopMicros            extra round trip through the pooler
     * @param trackPrepared        re-prepare statements on the session that runs them
     * @param log                  log sink of the inner pool
     */
    public ExternalPooler(DatabaseServer db, String name, Mode mode, int serverPoolSize, int maxClientConnections,
                          long hopMicros, boolean trackPrepared, Consumer<String> log) {
        this.s = db.scheduler();
        this.name = name;
        this.mode = mode;
        this.hopMicros = hopMicros;
        this.maxClientConnections = maxClientConnections;
        this.trackPrepared = trackPrepared;
        PoolConfig pc = PoolConfig.fixed(name + "-servers", serverPoolSize);
        pc.acquireTimeoutMicros = 5_000_000; // like query_wait_timeout: clients queue in the pooler
        this.servers = new ConnectionPool(db, pc, log).start();
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Scheduler scheduler() {
        return s;
    }

    /** @return the pooler's own pool of database sessions */
    public ConnectionPool serverPool() {
        return servers;
    }

    @Override
    public void open(Consumer<Conn> ok, Consumer<String> failed) {
        s.schedule(hopMicros, () -> {
            if (clients >= maxClientConnections) {
                refusedClients++;
                failed.accept("no more connections allowed (max_client_conn " + maxClientConnections + ")");
                return;
            }
            clients++;
            peakClients = Math.max(peakClients, clients);
            ok.accept(new Conn(name + "-client#" + (++nextId), this, s.now()));
        });
    }

    @Override
    public void close(Conn c) {
        if (c.closed) {
            return;
        }
        c.closed = true;
        clients--;
        if (c.attachment instanceof Lease pinned) {
            c.attachment = null;
            pinned.close();
        }
    }

    @Override
    public void execute(Conn c, Query q, Consumer<QueryResult> done) {
        statements++;
        long half = hopMicros / 2;
        s.schedule(half, () -> serverFor(c, lease -> {
            Conn server = lease.conn();
            Runnable run = () -> server.backend().execute(server, q, r -> {
                if (q.op() == Query.Op.PREPARE && r.ok()) {
                    c.prepared.add(q.key()); // remember it per client, for re-preparing
                }
                if (r.status() == QueryResult.Status.BROKEN) {
                    lease.markBroken();
                }
                if (mode == Mode.TRANSACTION) {
                    lease.close();
                }
                s.schedule(half, () -> done.accept(r));
            });
            if (trackPrepared && q.op() == Query.Op.EXECUTE && c.prepared.contains(q.key())
                    && !server.prepared.contains(q.key())) {
                rePrepares++;
                server.backend().execute(server, Query.prepare(q.key()), pr -> run.run());
            } else {
                run.run();
            }
        }, why -> s.schedule(half, () -> done.accept(QueryResult.error(why, name)))));
    }

    private void serverFor(Conn client, Consumer<Lease> ok, Consumer<String> failed) {
        if (mode == Mode.SESSION && client.attachment instanceof Lease pinned) {
            ok.accept(pinned);
            return;
        }
        servers.acquire(client.id(), "pooler", lease -> {
            if (mode == Mode.SESSION) {
                client.attachment = lease;
            }
            ok.accept(lease);
        }, f -> failed.accept("query_wait_timeout: no server connection (" + f + ")"));
    }

    /** @return client connections open */
    public int clients() {
        return clients;
    }

    /** @return most client connections open at once */
    public int peakClients() {
        return peakClients;
    }

    /** @return client connections refused */
    public long refusedClients() {
        return refusedClients;
    }

    /** @return statements relayed */
    public long statements() {
        return statements;
    }

    /** @return statements prepared again on another session */
    public long rePrepares() {
        return rePrepares;
    }

    /** @return the mode */
    public Mode mode() {
        return mode;
    }
}
