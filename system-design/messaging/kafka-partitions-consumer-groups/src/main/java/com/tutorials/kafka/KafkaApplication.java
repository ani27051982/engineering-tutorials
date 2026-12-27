package com.tutorials.kafka;

import com.tutorials.kafka.http.Json;
import com.tutorials.kafka.http.KafkaHttpServer;
import com.tutorials.kafka.http.LogService;
import com.tutorials.kafka.metrics.Metrics;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Starts the in-process log broker behind its HTTP API: 3 brokers and a topic
 * {@code events} with 6 partitions, replication factor 3 and min.insync.replicas 2.
 *
 * <p>{@code make run} starts it on port 18126.
 *
 * @author Animesh Kumar Dubey
 */
public final class KafkaApplication {

    /** Default port. */
    public static final int PORT = 18126;
    /** Pause between two rounds of retention and compaction. */
    static final long MAINTENANCE_MILLIS = 60_000;

    /**
     * A running service.
     *
     * @param service     the cluster
     * @param server      the HTTP server
     * @param maintenance runs retention and compaction
     */
    public record Running(LogService service, KafkaHttpServer server, ScheduledExecutorService maintenance) {

        /** Stops the HTTP server and the maintenance timer. */
        public void stop() {
            server.stop();
            maintenance.shutdownNow();
        }
    }

    private KafkaApplication() {
    }

    /**
     * @param port                 port (0 for any free port)
     * @param sessionTimeoutMicros consumer session timeout
     * @param log                  where JSON log lines go
     * @return the running service
     * @throws IOException if the port cannot be bound
     */
    public static Running start(int port, long sessionTimeoutMicros, Consumer<String> log) throws IOException {
        return start(port, sessionTimeoutMicros, MAINTENANCE_MILLIS, log);
    }

    /**
     * @param port                 port (0 for any free port)
     * @param sessionTimeoutMicros consumer session timeout
     * @param maintenanceMillis    pause between two rounds of retention and compaction
     * @param log                  where JSON log lines go
     * @return the running service
     * @throws IOException if the port cannot be bound
     */
    public static Running start(int port, long sessionTimeoutMicros, long maintenanceMillis, Consumer<String> log)
            throws IOException {
        Metrics metrics = new Metrics();
        long origin = System.nanoTime();
        LogService service = new LogService(3, () -> (System.nanoTime() - origin) / 1000, metrics,
                sessionTimeoutMicros);
        service.createTopic("events", 6, 3, 2);
        KafkaHttpServer server = new KafkaHttpServer(port, service, metrics, log);
        server.start();
        ScheduledExecutorService maintenance = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread t = new Thread(task, "maintenance");
            t.setDaemon(true);
            return t;
        });
        maintenance.scheduleWithFixedDelay(() -> maintain(service, log), maintenanceMillis, maintenanceMillis,
                TimeUnit.MILLISECONDS);
        return new Running(service, server, maintenance);
    }

    private static void maintain(LogService service, Consumer<String> log) {
        try {
            long removed = service.maintain();
            if (removed > 0) {
                log.accept(Json.write(Map.of("level", "INFO", "msg", "maintenance", "recordsRemoved", removed)));
            }
        } catch (RuntimeException e) { // an exception that escapes would end the timer for good
            log.accept(Json.write(Map.of("level", "ERROR", "msg", "maintenance failed", "error", e.toString())));
        }
    }

    /**
     * @param args optional port
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : PORT;
        Running r = start(port, 30_000_000, System.out::println);
        System.out.println("log broker listening on http://127.0.0.1:" + r.server().port());
    }
}
