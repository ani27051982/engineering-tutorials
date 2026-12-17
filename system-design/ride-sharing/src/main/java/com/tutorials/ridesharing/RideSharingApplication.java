package com.tutorials.ridesharing;

import com.tutorials.ridesharing.http.RideHttpServer;
import java.io.IOException;
import java.time.Clock;

/**
 * Starts the ride service behind its HTTP API on port 8084 (or the port given as the first
 * argument): {@code java -cp target/classes com.tutorials.ridesharing.RideSharingApplication}.
 *
 * @author Animesh Kumar Dubey
 */
public final class RideSharingApplication {

    private RideSharingApplication() {
    }

    /**
     * Entry point.
     *
     * @param args optional port
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8084;
        RideHttpServer server = new RideHttpServer(port, new RideService(Clock.systemUTC()));
        server.start();
        System.out.println("ride sharing listening on http://127.0.0.1:" + server.port());
    }
}
