package com.tutorials.messagequeue;

import com.tutorials.messagequeue.http.MessageQueueHttpServer;
import java.io.IOException;
import java.time.Clock;

/**
 * Starts the broker behind its HTTP API on port 18011 (or the port given as the first
 * argument): {@code java -cp target/classes com.tutorials.messagequeue.MessageQueueApplication}.
 *
 * @author Animesh Kumar Dubey
 */
public final class MessageQueueApplication {

    private MessageQueueApplication() {
    }

    /**
     * Entry point.
     *
     * @param args optional port
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 18011;
        // One structured JSON line per request on stdout (request id, route, status, latency).
        MessageQueueHttpServer server = new MessageQueueHttpServer(port, new Broker(Clock.systemUTC()),
                System.out::println);
        server.start();
        System.out.println("message queue listening on http://127.0.0.1:" + server.port());
    }
}
