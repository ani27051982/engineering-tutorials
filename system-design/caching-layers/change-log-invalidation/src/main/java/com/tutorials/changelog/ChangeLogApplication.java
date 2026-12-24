package com.tutorials.changelog;

import com.tutorials.changelog.http.CatalogHttpServer;
import com.tutorials.changelog.support.Pause;
import com.tutorials.changelog.support.TimeSource;
import java.io.IOException;

/**
 * Starts the catalogue service on port 18150, or on the port given as the first argument.
 *
 * @author Animesh Kumar Dubey
 */
public final class ChangeLogApplication {

    private ChangeLogApplication() {
    }

    /**
     * Entry point.
     *
     * @param args optional port
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 18150;
        CatalogService service = new CatalogService(CatalogService.Config.standard(), TimeSource.system(),
                Pause.real(), System.out::println);
        CatalogHttpServer server = new CatalogHttpServer(port, service, System.out::println);
        service.start();
        server.start();
        System.out.println("change-log invalidation listening on http://127.0.0.1:" + server.port());
    }
}
