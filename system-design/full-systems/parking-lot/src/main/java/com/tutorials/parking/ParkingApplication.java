package com.tutorials.parking;

import com.tutorials.parking.core.OffsetClock;
import com.tutorials.parking.core.Rand;
import com.tutorials.parking.core.SiteLayout;
import com.tutorials.parking.events.EventBus;
import com.tutorials.parking.http.Json;
import com.tutorials.parking.http.ParkingHttpServer;
import com.tutorials.parking.metrics.Metrics;
import com.tutorials.parking.model.GeoPoint;
import com.tutorials.parking.partition.PartitionMap;
import com.tutorials.parking.payment.FakeProvider;
import com.tutorials.parking.payment.PaymentService;
import com.tutorials.parking.payment.Sleeper;
import com.tutorials.parking.search.SearchService;
import com.tutorials.parking.sensor.SensorService;
import com.tutorials.parking.service.ParkingService;
import com.tutorials.parking.service.ServiceConfig;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Starts the parking system on port 18140 (or the port given as the first argument):
 * {@code java -cp target/classes com.tutorials.parking.ParkingApplication}.
 *
 * <p>In-process: three demo sites of one city on one partition's site service, a fake payment
 * provider with injectable faults, the central search fed by the occupancy events with a
 * one-second delay, debounced bay sensors per site, and a ticker that moves reservations into
 * their holds and releases no-shows.
 *
 * @author Animesh Kumar Dubey
 */
public final class ParkingApplication {

    /** Default port. */
    public static final int PORT = 18140;

    /** Search feed delay of the demo server. */
    public static final long FEED_LAG_MILLIS = 1_000;

    /** City centre of the demo sites. */
    public static final GeoPoint CITY = new GeoPoint(52.0, 5.0);

    /**
     * The running pieces.
     *
     * @param service site service
     * @param search  central search
     * @param server  HTTP server
     * @param clock   demo clock
     * @param stopper stops the background threads
     */
    public record Running(ParkingService service, SearchService search, ParkingHttpServer server, OffsetClock clock,
                          Runnable stopper) {

        /** Stops everything. */
        public void stop() {
            server.stop();
            stopper.run();
        }
    }

    private ParkingApplication() {
    }

    /** @return the three demo sites */
    public static List<SiteLayout> demoSites() {
        int[] floor = SiteLayout.standardFloor();
        return List.of(
                SiteLayout.uniform("s1", "Central Station", CITY.offsetKm(0.2, 0.1), 3, floor).withGates(2, 2),
                SiteLayout.uniform("s2", "Riverside Mall", CITY.offsetKm(-1.5, 0.8), 2, floor).withGates(2, 2),
                SiteLayout.uniform("s3", "Tech Park", CITY.offsetKm(2.4, -1.9), 2, floor).withGates(2, 2));
    }

    /**
     * @return the demo service settings: the standard tariff without the free grace period, so
     *         every exit in the HTTP load run is charged; payment retries 2 ms apart
     */
    public static ServiceConfig demoConfig() {
        ServiceConfig c = new ServiceConfig();
        c.tariff = c.tariff.withGraceMinutes(0);
        c.paymentBackoffMicros = 2_000;
        return c;
    }

    /**
     * Builds and starts everything.
     *
     * @param port TCP port, 0 for any free one
     * @param cfg  settings
     * @param log  receives JSON log lines
     * @return the running pieces
     * @throws IOException if the port cannot be bound
     */
    public static Running start(int port, ServiceConfig cfg, Consumer<String> log) throws IOException {
        OffsetClock clock = new OffsetClock();
        List<SiteLayout> sites = demoSites();
        EventBus bus = new EventBus();
        FakeProvider provider = new FakeProvider(new Rand(PORT), Sleeper.real(), 0, 3_000);
        PaymentService payments = new PaymentService(provider, Sleeper.real(), new Rand(PORT + 1), cfg.paymentAttempts,
                cfg.paymentBackoffMicros, cfg.freshKeyPerRetry);
        ParkingService service = new ParkingService(cfg, clock, sites, bus, provider, payments);
        Metrics metrics = new Metrics();
        service.registerMetrics(metrics);
        SearchService search = new SearchService(10 * 60_000L);
        ScheduledExecutorService background = Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "parking-background");
            t.setDaemon(true);
            return t;
        });
        for (SiteLayout s : sites) {
            search.register(s);
        }
        // the search feed: every occupancy event reaches the central index FEED_LAG_MILLIS later
        bus.subscribe(e -> background.schedule(() -> search.ingest(e), FEED_LAG_MILLIS, TimeUnit.MILLISECONDS));
        Map<String, SensorService> sensors = new LinkedHashMap<>();
        for (SiteLayout s : sites) {
            sensors.put(s.id(), new SensorService(service.garage(s.id()), false, 3));
        }
        PartitionMap partitions = new PartitionMap(4, 64);
        background.scheduleAtFixedRate(() -> {
            try {
                service.tick();
            } catch (RuntimeException e) { // an exception would silently end the schedule: no more holds, no more releases
                log.accept(Json.write(Map.of("level", "ERROR", "msg", "tick failed", "exception", e.toString())));
            }
        }, 1, 1, TimeUnit.SECONDS);
        ParkingHttpServer server = new ParkingHttpServer(port, service, search, sensors, partitions, clock, metrics,
                FEED_LAG_MILLIS, log);
        server.start();
        return new Running(service, search, server, clock, background::shutdownNow);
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
        System.out.println("parking system listening on http://127.0.0.1:" + r.server().port());
    }
}
