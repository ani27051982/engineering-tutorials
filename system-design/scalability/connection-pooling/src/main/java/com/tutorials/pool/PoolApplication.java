// Author: Animesh Kumar Dubey
package com.tutorials.pool;

import com.tutorials.pool.http.PoolHttpServer;
import com.tutorials.pool.metrics.Metrics;
import com.tutorials.pool.system.PoolSystem;
import com.tutorials.pool.system.RealTimeDriver;
import java.io.IOException;
import java.util.function.Consumer;

/**
 * Starts the pooled service on port 18136 (or the port given as the first argument):
 * {@code java -cp target/classes com.tutorials.pool.PoolApplication}.
 *
 * <p>In-process: two simulated database shards, each a primary and a replica, one pool per
 * shard and role (8 connections each), and a reports pool of 2 on shard 0's replica, all
 * driven in real time by one {@link RealTimeDriver} thread. One JSON log line per request
 * and per pool warning goes to standard output.
 *
 * @author Animesh Kumar Dubey
 */
public final class PoolApplication {

    /** The running pieces, so tests and the HTTP load run can start and stop them. */
    public record Running(PoolSystem system, RealTimeDriver driver, PoolHttpServer server, Metrics metrics) {

        /** Stops the server and the driver. */
        public void stop() {
            server.stop();
            driver.stop();
        }
    }

    private PoolApplication() {
    }

    /**
     * Builds and starts everything.
     *
     * @param port     TCP port, 0 for any free one
     * @param settings settings
     * @param log      receives JSON log lines
     * @return the running pieces
     * @throws IOException if the port cannot be bound
     */
    public static Running start(int port, PoolSystem.Settings settings, Consumer<String> log) throws IOException {
        PoolSystem system = new PoolSystem(settings, log);
        Metrics metrics = new Metrics();
        system.registerMetrics(metrics);
        RealTimeDriver driver = new RealTimeDriver(system);
        driver.start();
        PoolHttpServer server = new PoolHttpServer(port, system, driver, metrics, log);
        server.start();
        return new Running(system, driver, server, metrics);
    }

    /**
     * Entry point.
     *
     * @param args optional port
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 18136;
        Running r = start(port, new PoolSystem.Settings(), System.out::println);
        System.out.println("connection pooling service listening on http://127.0.0.1:" + r.server().port());
    }
}
