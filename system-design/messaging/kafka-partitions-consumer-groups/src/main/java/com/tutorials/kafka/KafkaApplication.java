package com.tutorials.kafka;

import com.tutorials.kafka.http.KafkaHttpServer;
import com.tutorials.kafka.http.LogService;
import com.tutorials.kafka.metrics.Metrics;
import java.io.IOException;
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

    /**
     * A running service.
     *
     * @param service the cluster
     * @param server  the HTTP server
     */
    public record Running(LogService service, KafkaHttpServer server) {

        /** Stops the HTTP server. */
        public void stop() {
            server.stop();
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
        Metrics metrics = new Metrics();
        long origin = System.nanoTime();
        LogService service = new LogService(3, () -> (System.nanoTime() - origin) / 1000, metrics,
                sessionTimeoutMicros);
        service.createTopic("events", 6, 3, 2);
        KafkaHttpServer server = new KafkaHttpServer(port, service, metrics, log);
        server.start();
        return new Running(service, server);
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
