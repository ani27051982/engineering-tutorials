package com.tutorials.architectures;

import com.tutorials.architectures.app.Shop;
import com.tutorials.architectures.http.ShopHttpServer;
import com.tutorials.architectures.metrics.Metrics;
import com.tutorials.architectures.micro.MicroservicesApp;
import com.tutorials.architectures.monolith.MonolithApp;
import com.tutorials.architectures.support.TimeSource;
import com.tutorials.architectures.tracing.Tracer;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Starts both deployments of the shop behind one public API on port 18121 (or the port given):
 * the modular monolith (one process, one database) and the microservices (five services on
 * free local ports, five databases, a registry). {@code --mode=microservices} makes that the
 * default for requests without {@code ?mode=}.
 *
 * <pre>
 * java -cp target/classes com.tutorials.architectures.ArchitecturesApplication 18121 --mode=monolith
 * </pre>
 *
 * @author Animesh Kumar Dubey
 */
public final class ArchitecturesApplication {

    private ArchitecturesApplication() {
    }

    /**
     * Entry point.
     *
     * @param args optional port and {@code --mode=monolith|microservices}
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        int port = 18121;
        String mode = "monolith";
        for (String a : args) {
            if (a.startsWith("--mode=")) {
                mode = a.substring("--mode=".length());
            } else {
                port = Integer.parseInt(a);
            }
        }
        Metrics metrics = new Metrics();
        TimeSource clock = TimeSource.system();
        Tracer tracer = new Tracer(clock, System.nanoTime());
        Map<String, Shop> shops = new LinkedHashMap<>();
        MonolithApp monolith = new MonolithApp(50, 1_000);
        monolith.startReconciliation(5_000, System.out::println);
        shops.put("monolith", monolith);
        shops.put("microservices", new MicroservicesApp(MicroservicesApp.Config.defaults(), clock, metrics, tracer,
                System.out::println));
        ShopHttpServer server = new ShopHttpServer(port, shops, mode, metrics, tracer, System.out::println);
        server.start();
        System.out.println("shop (modes " + shops.keySet() + ", default " + mode + ") listening on http://127.0.0.1:"
                + server.port());
    }
}
