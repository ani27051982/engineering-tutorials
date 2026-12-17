package com.tutorials.outbox;

import com.tutorials.outbox.http.OutboxHttpServer;
import com.tutorials.outbox.metrics.Metrics;
import com.tutorials.outbox.support.TimeSource;
import java.io.IOException;

/**
 * Starts the order service, its outbox, three polling relays, the broker and the inbox
 * consumer behind the HTTP API on port 18102 (or the port given as the first argument;
 * add {@code cdc} as the second argument for the log-tailing relay instead):
 * {@code java -cp target/classes com.tutorials.outbox.OutboxApplication 18102}.
 *
 * @author Animesh Kumar Dubey
 */
public final class OutboxApplication {

    private OutboxApplication() {
    }

    /**
     * Entry point.
     *
     * @param args optional port, optional {@code cdc}
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 18102;
        OutboxService.Settings settings = OutboxService.Settings.defaults();
        if (args.length > 1 && args[1].equalsIgnoreCase("cdc")) {
            settings = settings.withMode(com.tutorials.outbox.outbox.Outbox.Mode.CDC);
        }
        Metrics metrics = new Metrics();
        // One structured JSON line per request and per relay event on stdout.
        OutboxService service = new OutboxService(settings, TimeSource.system(), metrics, System.out::println);
        OutboxHttpServer server = new OutboxHttpServer(port, service, metrics, System.out::println);
        service.start(20);
        server.start();
        System.out.println("transactional outbox (" + settings.mode() + ") listening on http://127.0.0.1:"
                + server.port());
    }
}
