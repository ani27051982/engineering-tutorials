// Author: Animesh Kumar Dubey
package com.tutorials.tickets;

import com.tutorials.tickets.http.TicketHttpServer;
import com.tutorials.tickets.metrics.Metrics;
import com.tutorials.tickets.service.TicketPlatform;
import java.io.IOException;
import java.util.function.Consumer;

/**
 * Starts the ticket service on port 18143 (or the port given as the first argument):
 * {@code java -cp target/classes com.tutorials.tickets.TicketApplication}.
 *
 * <p>In-process: the demo catalogue (four cities, two cinemas with two screens each, a
 * stadium with a hot concert behind a waiting room), the hold service over four hold nodes
 * plus one for the concert, the booking saga with a fake payment provider that answers at
 * once, signed tickets and gate scanners. One JSON log line per request goes to standard
 * output.
 *
 * @author Animesh Kumar Dubey
 */
public final class TicketApplication {

    /** The default port. */
    public static final int PORT = 18143;

    /** The running pieces, so tests and the HTTP load run can start and stop them. */
    public record Running(TicketPlatform platform, TicketHttpServer server, Metrics metrics) {

        /** Stops the server and the background threads. */
        public void stop() {
            server.stop();
            platform.stop();
        }
    }

    private TicketApplication() {
    }

    /**
     * Builds and starts everything.
     *
     * @param port     TCP port, 0 for any free one
     * @param settings platform settings
     * @param log      receives JSON log lines
     * @return the running pieces
     * @throws IOException if the port cannot be bound
     */
    public static Running start(int port, TicketPlatform.Settings settings, Consumer<String> log) throws IOException {
        TicketPlatform platform = new TicketPlatform(settings);
        Metrics metrics = new Metrics();
        platform.registerMetrics(metrics);
        TicketHttpServer server;
        try {
            server = new TicketHttpServer(port, platform, metrics, log);
        } catch (IOException e) {
            platform.stop();
            throw e;
        }
        server.start();
        return new Running(platform, server, metrics);
    }

    /**
     * Entry point.
     *
     * @param args optional port
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : PORT;
        Running r = start(port, new TicketPlatform.Settings(), System.out::println);
        System.out.println("ticket service listening on http://127.0.0.1:" + r.server().port());
    }
}
