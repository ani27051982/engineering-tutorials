package com.tutorials.controlplane.sim;

import com.tutorials.controlplane.Platform;
import com.tutorials.controlplane.Secrets;
import com.tutorials.controlplane.control.Rollout;
import com.tutorials.controlplane.control.SettingsDatabase;
import com.tutorials.controlplane.data.DataServer;
import com.tutorials.controlplane.http.Http;
import com.tutorials.controlplane.settings.FeatureSwitch;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.support.Json;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * A short run of the real system on ports of this machine, while its parts are taken away and all
 * data servers are restarted twice. It checks what the customers get, and never how fast.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpLoadRun {

    private static final long PATIENCE_MS = 60_000;

    /** What a client sends, and the only status that is right for it. */
    private record Kind(String name, String key, String method, String path, int status) {
    }

    private final Platform platform;
    private final List<Kind> kinds;
    private final HttpClient http = Http.client(30_000);
    private final ConcurrentLinkedQueue<String> problems = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Long> micros = new ConcurrentLinkedQueue<>();
    private final AtomicLong floor = new AtomicLong(1);
    private final AtomicLong sent = new AtomicLong();
    private final AtomicLong brokenOrders = new AtomicLong();
    private final AtomicBoolean stop = new AtomicBoolean();

    private HttpLoadRun(Platform platform) {
        this.platform = platform;
        String acme = platform.customerKeys().get("acme");
        this.kinds = List.of(new Kind("a read", acme, "GET", "/catalog/7", 200),
                new Kind("an order", acme, "POST", "/orders", 201),
                new Kind("a read of orders", acme, "GET", "/orders", 200),
                new Kind("a wrong key", acme + "x", "GET", "/orders", 401),
                new Kind("an unknown path", acme, "GET", "/nothing", 404));
    }

    /**
     * Runs it.
     *
     * @param dir      an empty folder
     * @param clients  threads that send requests
     * @param requests how many requests must be answered in each of the four phases
     * @return the result; {@code problems} is empty if all is well
     * @throws Exception if a part cannot be started
     */
    public static Map<String, Object> run(Path dir, int clients, int requests) throws Exception {
        Platform.Config config = new Platform.Config(dir, 0, 4, Layout.small(), 200, 30_000, true,
                Rollout.Rule.standard(), Secrets.from(Map.of()), line -> { });
        try (Platform platform = new Platform(config)) {
            return new HttpLoadRun(platform).play(clients, requests);
        }
    }

    private Map<String, Object> play(int clients, int requests) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        List<Future<?>> work = new ArrayList<>();
        long began = System.nanoTime();
        for (int c = 0; c < clients; c++) {
            int client = c;
            work.add(pool.submit(() -> client(client)));
        }
        phase(requests);

        change(true);
        platform.stopControlPlane();
        restartAll();
        phase(requests);

        platform.stopStore();
        restartAll();
        check(platform.servers().stream().allMatch(s -> s.health().get("from").equals("disk")),
                "without a store the servers must start from their disks");
        phase(requests);

        platform.startStore();
        platform.startControlPlane();
        change(false);
        phase(requests);

        stop.set(true);
        for (Future<?> w : work) {
            w.get();
        }
        double seconds = (System.nanoTime() - began) / 1e9;
        pool.shutdown();
        long[] sorted = micros.stream().mapToLong(Long::longValue).sorted().toArray();
        return Json.map("requests", sent.get(), "orders_with_unknown_end", brokenOrders.get(), "restarts", 8,
                "settings_version_at_the_end", floor.get(), "seconds", seconds, "p50_ms",
                sorted[sorted.length / 2] / 1000.0, "p99_ms", sorted[sorted.length * 99 / 100] / 1000.0, "problems",
                problems.stream().distinct().limit(5).toList());
    }

    private void check(boolean holds, String what) {
        if (!holds) {
            problems.add(what);
        }
    }

    /** Waits for a state. How long that takes depends on the machine, and nothing else depends on it. */
    private void await(BooleanSupplier state, String what) throws InterruptedException {
        long until = System.nanoTime() + PATIENCE_MS * 1_000_000;
        while (!state.getAsBoolean() && System.nanoTime() < until) {
            Thread.sleep(10);
        }
        check(state.getAsBoolean(), "still waiting: " + what);
    }

    private void phase(int requests) throws InterruptedException {
        long goal = sent.get() + requests;
        await(() -> sent.get() >= goal, requests + " more requests");
    }

    /** Switches the gift cards and waits until all servers have the new version. */
    private void change(boolean on) throws InterruptedException {
        SettingsDatabase db = platform.database();
        SettingsDatabase.Version now = db.newest();
        long version = db.commit(now.number(), now.settings().withSwitch("gift-cards", new FeatureSwitch("gift-cards",
                on)), false, true, "load run", "").number();
        await(() -> platform.servers().stream().allMatch(s -> s.agent().live().version() == version),
                "version " + version + " on all servers");
        // From now on nobody may get an answer from an older version.
        floor.set(version);
    }

    private void restartAll() throws IOException {
        for (int i = 0; i < platform.servers().size(); i++) {
            long before = platform.servers().get(i).agent().live().version();
            platform.restartServer(i);
            DataServer after = platform.servers().get(i);
            check(after.agent().ready() && after.agent().live().version() >= before, "server " + (i + 1)
                    + " went back from version " + before);
        }
    }

    private void client(int client) {
        for (int i = client; !stop.get(); i++) {
            Kind kind = kinds.get(i % kinds.size());
            long atLeast = floor.get();
            long began = System.nanoTime();
            try {
                HttpResponse<byte[]> r = Http.send(http, HttpRequest.newBuilder(URI.create("http://"
                                + platform.customerAddress() + kind.path())).header("Authorization", "Bearer "
                                + kind.key()).method(kind.method(), HttpRequest.BodyPublishers.noBody()).build());
                micros.add((System.nanoTime() - began) / 1_000);
                // An order that was under way in a server that died may be there or not. That is the truth, so 502
                // is right. A read has no such excuse: the balancer asks the next server.
                if (kind.method().equals("POST") && r.statusCode() == 502) {
                    brokenOrders.incrementAndGet();
                } else {
                    check(r.statusCode() == kind.status(), kind.name() + " got " + r.statusCode() + " "
                            + new String(r.body(), StandardCharsets.UTF_8));
                    long version = r.headers().firstValueAsLong("X-Settings-Version").orElse(0);
                    check(version >= atLeast, "an answer from version " + version + " after " + atLeast);
                }
            } catch (IOException e) {
                check(false, "no answer: " + e);
            }
            sent.incrementAndGet();
        }
    }
}
