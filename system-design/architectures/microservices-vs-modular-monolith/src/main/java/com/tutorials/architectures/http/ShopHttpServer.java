package com.tutorials.architectures.http;

import com.tutorials.architectures.app.Shop;
import com.tutorials.architectures.http.JsonHttpServer.Request;
import com.tutorials.architectures.http.JsonHttpServer.Response;
import com.tutorials.architectures.metrics.Metrics;
import com.tutorials.architectures.micro.Wire;
import com.tutorials.architectures.modules.catalog.Product;
import com.tutorials.architectures.modules.orders.CheckoutResult;
import com.tutorials.architectures.tracing.Span;
import com.tutorials.architectures.tracing.Tracer;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.function.Consumer;

/**
 * The public API: the SAME routes for both deployments. {@code ?mode=monolith} or
 * {@code ?mode=microservices} picks one per request; without it, the mode given at startup
 * ({@code --mode}) is used. In microservices mode this process is the API gateway.
 *
 * <ul>
 *   <li>{@code GET /products?limit=20}, {@code GET /products/{sku}}</li>
 *   <li>{@code POST /cart/{user}/items} {@code {"sku":"sku-001","qty":2}}, {@code GET /cart/{user}}</li>
 *   <li>{@code POST /checkout} {@code {"userId":"u1","checkoutId":"c-1"}}: 201 confirmed, 202 not finished
 *       yet (ask {@code GET /orders/ord-c-1}), 402 declined, 409 out of stock, empty or changed cart,
 *       503 failed, 504 outcome unknown (no answer in time and no checkoutId to ask for)</li>
 *   <li>{@code GET /orders/{id}}, {@code GET /stock/{sku}}</li>
 *   <li>{@code GET /topology}, {@code GET /stats}, {@code GET /traces/{traceId}}</li>
 *   <li>{@code POST /admin/stop/{component}}, {@code POST /admin/start/{component}}
 *       ({@code process} in the monolith, a service name in the microservices),
 *       {@code POST /admin/psp} {@code {"latencyMs":1500,"down":false}}</li>
 *   <li>{@code GET /health}, {@code GET /metrics}</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ShopHttpServer {

    private final JsonHttpServer server;
    private final Map<String, Shop> shops;
    private final String defaultMode;
    private final Tracer tracer;

    /**
     * Creates and binds (does not start) the server.
     *
     * @param port        TCP port (0 = free port)
     * @param shops       mode name to deployment
     * @param defaultMode the mode used without {@code ?mode=}
     * @param metrics     registry
     * @param tracer      tracer
     * @param log         log lines
     * @throws IOException if the port cannot be bound
     */
    public ShopHttpServer(int port, Map<String, Shop> shops, String defaultMode, Metrics metrics, Tracer tracer,
                          Consumer<String> log) throws IOException {
        if (!shops.containsKey(defaultMode)) {
            throw new IllegalArgumentException("unknown default mode " + defaultMode);
        }
        this.shops = shops;
        this.defaultMode = defaultMode;
        this.tracer = tracer;
        this.server = new JsonHttpServer("shop", port, 32, metrics, tracer, log);
        server.label("mode", this::modeLabel);
        routes(metrics);
        gauges(metrics);
    }

    /**
     * Gauges read at scrape time from each deployment: commits, rollbacks and conflicts per
     * database, orders by status and processes up, all labelled by mode; and the sagas that are
     * not finished (the monolith has none).
     */
    private void gauges(Metrics metrics) {
        for (String[] g : new String[][] {{"commits", "Committed transactions"},
                {"rollbacks", "Rolled back transactions"}, {"conflicts", "Optimistic-concurrency conflicts"}}) {
            metrics.gauge("db_" + g[0], g[1] + " per database", () -> {
                List<Metrics.Sample> out = new ArrayList<>();
                shops.forEach((mode, shop) -> {
                    Object dbs = shop.stats().get("databases");
                    if (dbs instanceof Map<?, ?> m) {
                        m.forEach((name, st) -> {
                            Object v = st instanceof Map<?, ?> sm ? sm.get(g[0]) : null;
                            if (v instanceof Number n) {
                                out.add(new Metrics.Sample(labels("mode", mode, "database", name.toString()),
                                        n.doubleValue()));
                            }
                        });
                    }
                });
                return out;
            });
        }
        metrics.gauge("orders", "Orders by status", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            shops.forEach((mode, shop) -> {
                if (shop.stats().get("orders") instanceof Map<?, ?> m) {
                    m.forEach((status, n) -> out.add(new Metrics.Sample(labels("mode", mode,
                            "status", status.toString()), ((Number) n).doubleValue())));
                }
            });
            return out;
        });
        for (String[] g : new String[][] {{"unfinished_sagas", "unfinished", "Sagas running or waiting for recovery"},
                {"oldest_unfinished_saga_seconds", "oldestSeconds", "Age of the oldest unfinished saga"}}) {
            metrics.gauge(g[0], g[2], () -> {
                List<Metrics.Sample> out = new ArrayList<>();
                shops.forEach((mode, shop) -> {
                    if (shop.stats().get("sagas") instanceof Map<?, ?> m) {
                        out.add(new Metrics.Sample(labels("mode", mode), ((Number) m.get(g[1])).doubleValue()));
                    }
                });
                return out;
            });
        }
        metrics.gauge("processes_up", "Application processes that are up", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            shops.forEach((mode, shop) -> {
                long up = 0;
                if (shop.topology().get("processes") instanceof List<?> procs) {
                    for (Object p : procs) {
                        if (p instanceof Map<?, ?> pm && !Boolean.FALSE.equals(pm.get("up"))) {
                            up++;
                        }
                    }
                }
                out.add(new Metrics.Sample(labels("mode", mode), up));
            });
            return out;
        });
    }

    private String modeLabel(Request r) {
        String m = r.query().get("mode");
        return m != null && shops.containsKey(m) ? m : defaultMode;
    }

    private Shop shop(Request r) {
        String m = r.query().get("mode");
        if (m == null || m.isEmpty()) {
            return shops.get(defaultMode);
        }
        Shop s = shops.get(m);
        if (s == null) {
            throw new IllegalArgumentException("unknown mode " + m + "; use one of " + shops.keySet());
        }
        return s;
    }

    /** Labels in the given order (Map.of has no stable order, and a scrape must be stable). */
    private static Map<String, String> labels(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    private static Map<String, Object> obj(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private void routes(Metrics metrics) {
        server.route("GET", "/health", r -> Response.ok(obj("status", "ok", "modes", new ArrayList<>(shops.keySet()),
                "defaultMode", defaultMode)));
        server.route("GET", "/metrics", r -> Response.ok(metrics.scrape()));
        server.route("GET", "/products", r -> {
            int limit = Integer.parseInt(r.query().getOrDefault("limit", "20"));
            if (limit < 1 || limit > 1_000) {
                throw new IllegalArgumentException("limit must be 1 to 1000");
            }
            List<Object> out = new ArrayList<>();
            for (Product p : shop(r).products(limit)) {
                out.add(Wire.product(p));
            }
            return Response.ok(obj("mode", shop(r).mode(), "products", out));
        });
        server.route("GET", "/products/{sku}", r -> Response.ok(Wire.product(shop(r).product(r.param("sku"))
                .orElseThrow(() -> new NoSuchElementException("no product " + r.param("sku"))))));
        server.route("POST", "/cart/{user}/items", r -> {
            Map<String, Object> b = r.json();
            long qty = b.containsKey("qty") ? Wire.num(b, "qty") : 1;
            if (qty < 1 || qty > 100) {
                throw new IllegalArgumentException("qty must be 1 to 100");
            }
            return Response.ok(Wire.cart(shop(r).addToCart(r.param("user"), Wire.str(b, "sku"), (int) qty)));
        });
        server.route("GET", "/cart/{user}", r -> Response.ok(Wire.cart(shop(r).cart(r.param("user")))));
        server.route("POST", "/checkout", r -> {
            Map<String, Object> b = r.json();
            Object id = b.get("checkoutId");
            Shop shop = shop(r);
            CheckoutResult c = shop.checkout(Wire.str(b, "userId"), id == null ? null : id.toString());
            Map<String, Object> body = Wire.checkout(c);
            body.put("mode", shop.mode());
            return Response.of(c.outcome().httpStatus(), body);
        });
        server.route("GET", "/orders/{id}", r -> Response.ok(Wire.order(shop(r).order(r.param("id"))
                .orElseThrow(() -> new NoSuchElementException("no order " + r.param("id"))))));
        server.route("GET", "/stock/{sku}", r -> Response.ok(obj("sku", r.param("sku"),
                "available", (long) shop(r).available(r.param("sku")))));
        server.route("GET", "/topology", r -> Response.ok(shop(r).topology()));
        server.route("GET", "/stats", r -> Response.ok(shop(r).stats()));
        server.route("GET", "/traces/{traceId}", r -> {
            List<Object> out = new ArrayList<>();
            for (Span s : tracer.trace(r.param("traceId"))) {
                out.add(obj("service", s.service(), "kind", s.kind(), "name", s.name(), "spanId", s.spanId(),
                        "parentId", s.parentId() == null ? "" : s.parentId(), "durationMs", s.durationMicros() / 1000.0,
                        "status", (long) s.status()));
            }
            if (out.isEmpty()) {
                throw new NoSuchElementException("no spans for trace " + r.param("traceId"));
            }
            return Response.ok(obj("traceId", r.param("traceId"), "spans", out));
        });
        server.route("POST", "/admin/stop/{component}", r -> {
            shop(r).stop(r.param("component"));
            return Response.ok(obj("stopped", r.param("component"), "mode", shop(r).mode()));
        });
        server.route("POST", "/admin/start/{component}", r -> {
            shop(r).start(r.param("component"));
            return Response.ok(obj("started", r.param("component"), "mode", shop(r).mode()));
        });
        server.route("POST", "/admin/psp", r -> {
            Map<String, Object> b = r.json();
            Shop shop = shop(r);
            if (b.containsKey("latencyMs")) {
                shop.psp().setLatencyMs(Wire.num(b, "latencyMs"));
            }
            if (b.get("down") instanceof Boolean d) {
                shop.psp().setDown(d);
            }
            return Response.ok(shop.psp().stats());
        });
    }

    /** Starts serving. */
    public void start() {
        server.start();
    }

    /** Stops serving. */
    public void stop() {
        server.stop();
    }

    /** @return the bound port */
    public int port() {
        return server.port();
    }
}
