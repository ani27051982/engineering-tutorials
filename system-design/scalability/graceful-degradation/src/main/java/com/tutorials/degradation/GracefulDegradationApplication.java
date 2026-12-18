package com.tutorials.degradation;

import com.tutorials.degradation.backend.Backends;
import com.tutorials.degradation.backend.FaultSchedule;
import com.tutorials.degradation.core.Config;
import com.tutorials.degradation.core.DependencySpec;
import com.tutorials.degradation.core.FeatureFlags;
import com.tutorials.degradation.core.Rand;
import com.tutorials.degradation.core.Router;
import com.tutorials.degradation.engine.CheckoutService;
import com.tutorials.degradation.engine.PageService;
import com.tutorials.degradation.engine.RealCalls;
import com.tutorials.degradation.http.DegradationHttpServer;
import com.tutorials.degradation.metrics.Metrics;
import com.tutorials.degradation.model.Dependency;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Starts the product page service on port 18139 (or the port given as the first argument):
 * {@code java -cp target/classes com.tutorials.degradation.GracefulDegradationApplication}.
 *
 * <p>In-process: three regions ({@code eu}, {@code us}, {@code ap}), the eight page
 * dependencies and the cart as fakes that sleep for a sampled latency on virtual threads,
 * breakers per dependency and shard, a brownout controller and a write-path monitor per
 * region ticking once a second. Dependencies start healthy; {@code POST /faults} breaks them.
 *
 * @author Animesh Kumar Dubey
 */
public final class GracefulDegradationApplication {

    /** Default port. */
    public static final int PORT = 18139;

    /** Regions served. */
    public static final List<String> REGIONS = List.of("eu", "us", "ap");

    /**
     * The running pieces, so tests and the HTTP load run can start and stop them.
     *
     * @param pages    page service
     * @param checkout checkout
     * @param server   HTTP server
     * @param router   region router
     * @param clock    microseconds since start
     * @param stopper  stops the ticker and the call threads
     */
    public record Running(PageService pages, CheckoutService checkout, DegradationHttpServer server, Router router,
                          LongSupplier clock, Runnable stopper) {

        /** Stops everything. */
        public void stop() {
            server.stop();
            stopper.run();
        }
    }

    private GracefulDegradationApplication() {
    }

    /**
     * @return the settings of the demo service: the simulation's design scaled to real time
     *         on one machine (dependencies answer in 1 to 4 ms, timeouts 10 to 20 ms, page
     *         budget 60 ms)
     */
    public static Config demoConfig() {
        Config c = Config.defaults();
        c.seed = PORT;
        c.budgetMicros = 60_000;
        c.reserveMicros = 2_000;
        c.overheadMicros = 0;
        long ms = 1_000;
        long hour = 3_600_000_000L;
        c.specs.put(Dependency.CATALOGUE, new DependencySpec(15 * ms, 1_000, 0.4, 1.0, 0.2, hour));
        c.specs.put(Dependency.PRICE, new DependencySpec(12 * ms, 800, 0.4, 0, 0.1, 10 * 60_000_000L));
        c.specs.put(Dependency.INVENTORY, new DependencySpec(12 * ms, 900, 0.4, 1.0, 0.1, 2 * 60_000_000L));
        c.specs.put(Dependency.REVIEWS, new DependencySpec(15 * ms, 2_000, 0.4, 0, 0.4, hour));
        c.specs.put(Dependency.RECOMMENDATIONS, new DependencySpec(20 * ms, 3_500, 0.4, 0, 1.2, 0));
        c.specs.put(Dependency.PERSONALISATION, new DependencySpec(15 * ms, 2_500, 0.4, 0, 0.8, 0));
        c.specs.put(Dependency.ADS, new DependencySpec(15 * ms, 3_000, 0.4, 0, 0.8, 0));
        c.specs.put(Dependency.SHIPPING, new DependencySpec(12 * ms, 1_200, 0.4, 0, 0.2, 0));
        c.specs.put(Dependency.CART, new DependencySpec(10 * ms, 500, 0.4, 0, 0, 0));
        return c;
    }

    /**
     * Builds and starts everything.
     *
     * @param port   TCP port, 0 for any free one
     * @param config settings
     * @param log    receives JSON log lines
     * @return the running pieces
     * @throws IOException if the port cannot be bound
     */
    public static Running start(int port, Config config, Consumer<String> log) throws IOException {
        long t0 = System.nanoTime();
        LongSupplier clock = () -> (System.nanoTime() - t0) / 1_000;
        Map<String, Double> db = new LinkedHashMap<>();
        for (String r : REGIONS) {
            db.put(r, 50_000.0);
        }
        Backends backends = new Backends(config, new Rand(config.seed), new FaultSchedule(), db);
        PageService pages = new PageService(config, REGIONS, backends, new FeatureFlags(), log);
        CheckoutService checkout = new CheckoutService(config, pages);
        Metrics metrics = new Metrics();
        pages.registerMetrics(metrics);
        checkout.registerMetrics(metrics);
        Router router = new Router(REGIONS);
        RealCalls runner = new RealCalls(backends, config, clock);
        runner.warmUp(REGIONS.get(0), 30);
        ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "brownout-ticker");
            t.setDaemon(true);
            return t;
        });
        ticker.scheduleAtFixedRate(() -> pages.tick(clock.getAsLong()), config.tickMicros, config.tickMicros,
                TimeUnit.MICROSECONDS);
        DegradationHttpServer server = new DegradationHttpServer(port, pages, checkout, router, runner, metrics,
                clock, log);
        server.start();
        return new Running(pages, checkout, server, router, clock, () -> {
            ticker.shutdownNow();
            runner.close();
        });
    }

    /**
     * Entry point.
     *
     * @param args optional port
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : PORT;
        Running r = start(port, demoConfig(), System.out::println);
        System.out.println("product page service listening on http://127.0.0.1:" + r.server().port());
    }
}
