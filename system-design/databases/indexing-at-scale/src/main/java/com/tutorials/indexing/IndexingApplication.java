package com.tutorials.indexing;

import com.tutorials.indexing.http.IndexingHttpServer;
import com.tutorials.indexing.metrics.Metrics;
import com.tutorials.indexing.support.TimeSource;
import java.io.IOException;

/**
 * Starts the indexing service (an {@code orders} table of 50,000 rows with its indexes, the
 * planner, and a 16-shard copy with local and global indexes) behind the HTTP API on port 18119,
 * or the port given as the first argument:
 * {@code java -cp target/classes com.tutorials.indexing.IndexingApplication 18119}.
 *
 * @author Animesh Kumar Dubey
 */
public final class IndexingApplication {

    private IndexingApplication() {
    }

    /**
     * Entry point.
     *
     * @param args optional port
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 18119;
        Metrics metrics = new Metrics();
        // One structured JSON line per request and per index event on stdout.
        IndexingService service = new IndexingService(IndexingService.Config.defaults(), TimeSource.system(),
                metrics, System.out::println);
        IndexingHttpServer server = new IndexingHttpServer(port, service, metrics, System.out::println);
        service.start();
        server.start();
        System.out.println("indexing service listening on http://127.0.0.1:" + server.port());
    }
}
