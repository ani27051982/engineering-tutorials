package support;

import com.sun.net.httpserver.HttpServer;
import com.tutorials.java18.simplewebserver.SimpleWebServerExample;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.nio.file.Path;

/**
 * Child-JVM program for the resolver integration test: serves the sample site and fetches it
 * through the made-up host name {@code web.tutorial.test}.
 *
 * <p>Only a JVM that has {@code samples/inet-resolver} on its class path can resolve that
 * name, because the JDK then installs the tutorial resolver (JEP 418) for every look-up,
 * including the one {@link HttpClient} does before it connects.
 *
 * @author Animesh Kumar Dubey
 */
public final class ResolverHttpProbe {

    private ResolverHttpProbe() {
    }

    /** Prints "status body" of GET http://web.tutorial.test:&lt;port&gt;/notes.txt. */
    public static void main(String[] args) {
        Path site = SimpleWebServerExample.createSampleSite();
        HttpServer server = SimpleWebServerExample.startFileServer(site);
        try {
            URI byName = URI.create("http://web.tutorial.test:" + server.getAddress().getPort());
            HttpResponse<String> response = SimpleWebServerExample.get(HttpClient.newHttpClient(), byName, "/notes.txt");
            System.out.println(response.statusCode() + " " + response.body());
        } finally {
            server.stop(0);
            SimpleWebServerExample.deleteTree(site);
        }
    }
}
