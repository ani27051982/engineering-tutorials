package com.tutorials.writepolicies;

import com.tutorials.writepolicies.http.ItemsHttpServer;
import com.tutorials.writepolicies.metrics.Metrics;
import com.tutorials.writepolicies.support.TimeSource;
import java.io.IOException;

/**
 * Starts one deployment per cache policy (each a slow in-memory database behind a
 * three-node consistent-hash cache cluster) behind the HTTP API on port 18112, or the port
 * given as the first argument:
 * {@code java -cp target/classes com.tutorials.writepolicies.WritePoliciesApplication 18112}.
 *
 * @author Animesh Kumar Dubey
 */
public final class WritePoliciesApplication {

    private WritePoliciesApplication() {
    }

    /**
     * Entry point.
     *
     * @param args optional port
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 18112;
        Metrics metrics = new Metrics();
        // One structured JSON line per request and per node event on stdout.
        WritePoliciesService service = new WritePoliciesService(WritePoliciesService.Config.defaults(),
                TimeSource.system(), metrics, System.out::println);
        ItemsHttpServer server = new ItemsHttpServer(port, service, metrics, System.out::println);
        service.start(5);
        server.start();
        System.out.println("cache write policies " + service.policies() + " listening on http://127.0.0.1:"
                + server.port());
    }
}
