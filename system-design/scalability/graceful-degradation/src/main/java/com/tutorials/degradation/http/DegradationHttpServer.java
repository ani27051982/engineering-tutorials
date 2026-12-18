package com.tutorials.degradation.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.degradation.backend.Backends;
import com.tutorials.degradation.backend.Fault;
import com.tutorials.degradation.core.Breaker;
import com.tutorials.degradation.core.BrownoutController;
import com.tutorials.degradation.core.Config;
import com.tutorials.degradation.core.DependencySpec;
import com.tutorials.degradation.core.Hashing;
import com.tutorials.degradation.core.Levels;
import com.tutorials.degradation.core.Router;
import com.tutorials.degradation.engine.CheckoutService;
import com.tutorials.degradation.engine.PageRequest;
import com.tutorials.degradation.engine.PageService;
import com.tutorials.degradation.engine.RealCalls;
import com.tutorials.degradation.metrics.Metrics;
import com.tutorials.degradation.model.Dependency;
import com.tutorials.degradation.model.Page;
import com.tutorials.degradation.model.PageStatus;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * HTTP API of the product page service.
 *
 * <ul>
 *   <li>{@code GET /products/{sku}?region=eu&user=u-1}: the page; 200 (full or degraded) or
 *       503 (failed). Headers: {@code X-Degradation-Level}, {@code X-Degraded} (what is not
 *       live, e.g. {@code price=stale-42s,ads=hidden}), {@code X-Stale-Max-Age} (seconds),
 *       {@code X-Read-Only}, {@code X-Served-By}</li>
 *   <li>{@code POST /checkout}: re-validates price and stock; 200, 409 or 503</li>
 *   <li>{@code GET|POST /brownout}, {@code GET|POST|DELETE /flags}, {@code GET /breakers},
 *       {@code GET|POST|DELETE /faults}, {@code GET|POST|DELETE /routes},
 *       {@code POST /prices}, {@code POST /stock}, {@code GET /dependencies}</li>
 *   <li>{@code GET /health}, {@code GET /metrics}</li>
 * </ul>
 * Every response carries {@code X-Request-Id}; every request writes one JSON log line with
 * the request id, and for pages the region, brownout level and degraded components.
 *
 * @author Animesh Kumar Dubey
 */
public final class DegradationHttpServer {

    /** Header carrying the request id. */
    public static final String REQUEST_ID = "X-Request-Id";

    // Per-request state lives in locals and these ThreadLocals, never in HttpExchange
    // attributes: on JDK 21 those belong to the shared HttpContext, not to the request.
    private static final ThreadLocal<Integer> STATUS = new ThreadLocal<>();
    private static final ThreadLocal<Map<String, Object>> EXTRA = new ThreadLocal<>();

    private final HttpServer server;
    private final ExecutorService executor;
    private final Config cfg;
    private final PageService pages;
    private final CheckoutService checkout;
    private final Router router;
    private final RealCalls runner;
    private final Metrics metrics;
    private final LongSupplier clock;
    private final Consumer<String> log;
    private final AtomicLong requestIds = new AtomicLong();

    /**
     * Creates and binds (but does not start) the server.
     *
     * @param port     TCP port on 127.0.0.1; 0 picks a free one
     * @param pages    the page service
     * @param checkout checkout
     * @param router   region router
     * @param runner   real-time call runner
     * @param metrics  registry served on {@code /metrics}
     * @param clock    microseconds since start
     * @param log      receives one JSON line per request
     * @throws IOException if the port cannot be bound
     */
    public DegradationHttpServer(int port, PageService pages, CheckoutService checkout, Router router,
                                 RealCalls runner, Metrics metrics, LongSupplier clock, Consumer<String> log)
            throws IOException {
        System.setProperty("sun.net.httpserver.nodelay", "true"); // no 40 ms Nagle delay on keep-alive
        this.cfg = pages.config();
        this.pages = pages;
        this.checkout = checkout;
        this.router = router;
        this.runner = runner;
        this.metrics = metrics;
        this.clock = clock;
        this.log = log;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.executor = Executors.newFixedThreadPool(32);
        server.setExecutor(executor);
        server.createContext("/", this::route);
    }

    /** Starts accepting requests. */
    public void start() {
        server.start();
    }

    /** Stops the server and its threads. */
    public void stop() {
        server.stop(0);
        executor.shutdownNow();
    }

    /** @return the bound port */
    public int port() {
        return server.getAddress().getPort();
    }

    private void route(HttpExchange ex) throws IOException {
        long started = System.nanoTime();
        String requestId = requestId(ex);
        ex.getResponseHeaders().set(REQUEST_ID, requestId);
        STATUS.set(500);
        EXTRA.set(new LinkedHashMap<>());
        String[] p = ex.getRequestURI().getPath().replaceAll("/+$", "").split("/");
        String routeLabel = routeLabel(ex.getRequestMethod(), p);
        try {
            dispatch(ex, requestId, ex.getRequestMethod(), p);
        } finally {
            int status = STATUS.get();
            Map<String, Object> extra = EXTRA.get();
            STATUS.remove();
            EXTRA.remove();
            long micros = (System.nanoTime() - started) / 1000;
            metrics.counter("http_requests_total", "HTTP requests by route and status", "route", routeLabel,
                    "status", Integer.toString(status)).inc();
            metrics.histogram("http_request_seconds", "HTTP request latency by route", "route", routeLabel)
                    .record(micros);
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("ts", Instant.now().toString());
            line.put("level", status >= 500 ? "ERROR" : status >= 400 ? "WARN" : "INFO");
            line.put("msg", "request");
            line.put("requestId", requestId);
            line.put("method", ex.getRequestMethod());
            line.put("path", ex.getRequestURI().getPath());
            line.put("route", routeLabel);
            line.put("status", status);
            line.putAll(extra);
            line.put("latencyMs", micros / 1000.0);
            log.accept(Json.write(line));
        }
    }

    private String requestId(HttpExchange ex) {
        String given = ex.getRequestHeaders().getFirst(REQUEST_ID);
        if (given != null && given.matches("[A-Za-z0-9._-]{1,64}")) {
            return given;
        }
        return String.format("req-%06d", requestIds.incrementAndGet());
    }

    /**
     * @param method HTTP method
     * @param p      path split on "/"
     * @return a low-cardinality route label (the SKU replaced by {sku})
     */
    static String routeLabel(String method, String[] p) {
        if (p.length < 2) {
            return method + " /";
        }
        StringBuilder b = new StringBuilder(method).append(' ');
        for (int i = 1; i < p.length; i++) {
            boolean id = i == 2 && p[1].equals("products");
            b.append('/').append(id ? "{sku}" : p[i]);
        }
        return b.toString();
    }

    private void dispatch(HttpExchange ex, String requestId, String method, String[] p) throws IOException {
        try (ex) {
            try {
                String head = p.length < 2 ? "" : p[1];
                switch (head) {
                    case "health" -> send(ex, 200, Map.of("status", "ok"));
                    case "products" -> product(ex, requestId, method, p);
                    case "checkout" -> checkout(ex, method);
                    case "prices" -> prices(ex, method);
                    case "stock" -> stock(ex, method);
                    case "brownout" -> brownout(ex, method);
                    case "flags" -> flags(ex, method);
                    case "breakers" -> requireGet(ex, method, this::breakersView);
                    case "faults" -> faults(ex, method);
                    case "routes" -> routes(ex, method);
                    case "dependencies" -> requireGet(ex, method, this::dependenciesView);
                    case "metrics" -> metricsEndpoint(ex, method);
                    default -> send(ex, 404, error("unknown route"));
                }
            } catch (NoSuchElementException e) {
                send(ex, 404, error(e.getMessage()));
            } catch (IllegalArgumentException | ClassCastException | NullPointerException e) {
                send(ex, 400, error(e.getMessage() == null ? "bad request" : e.getMessage()));
            }
        }
    }

    private interface Body {
        Object get();
    }

    private void requireGet(HttpExchange ex, String method, Body body) throws IOException {
        if (!method.equals("GET")) {
            send(ex, 405, error("use GET"));
            return;
        }
        send(ex, 200, body.get());
    }

    private void product(HttpExchange ex, String requestId, String method, String[] p) throws IOException {
        if (p.length != 3) {
            send(ex, 404, error("use /products/{sku}"));
            return;
        }
        if (!method.equals("GET")) {
            send(ex, 405, error("use GET"));
            return;
        }
        String sku = p[2];
        if (!sku.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException("bad sku");
        }
        Map<String, String> q = query(ex);
        String home = q.getOrDefault("region", pages.regions().get(0));
        if (!pages.regions().contains(home)) {
            throw new IllegalArgumentException("unknown region " + home + "; use one of " + pages.regions());
        }
        String user = q.getOrDefault("user", "anonymous");
        String serving = router.route(home, Math.floorMod(Hashing.fnv(user), 10_000) / 10_000.0);
        long now = clock.getAsLong();
        Page page = pages.render(new PageRequest(requestId, serving, sku, user), now, now, runner, (t, r) -> r.run());
        pages.pageDone(page);
        Map<String, Object> extra = EXTRA.get();
        extra.put("region", serving);
        extra.put("sku", sku);
        extra.put("brownoutLevel", page.level());
        extra.put("page", page.status().name());
        List<String> degraded = page.degradedParts();
        if (!degraded.isEmpty()) {
            extra.put("degraded", degraded);
        }
        var h = ex.getResponseHeaders();
        h.set("X-Degradation-Level", Integer.toString(page.level()));
        h.set("X-Served-By", serving);
        if (!degraded.isEmpty()) {
            h.set("X-Degraded", String.join(",", degraded));
        }
        if (page.maxStaleSeconds() > 0 || degraded.stream().anyMatch(s -> s.contains("=stale"))) {
            h.set("X-Stale-Max-Age", Long.toString(page.maxStaleSeconds()));
        }
        if (page.readOnly()) {
            h.set("X-Read-Only", "true");
        }
        if (page.status() == PageStatus.FAILED) {
            h.set("Retry-After", "1");
            send(ex, 503, page.toMap());
        } else {
            send(ex, 200, page.toMap());
        }
    }

    private void checkout(HttpExchange ex, String method) throws IOException {
        if (!method.equals("POST")) {
            send(ex, 405, error("use POST"));
            return;
        }
        Map<String, Object> b = Json.parseObject(body(ex));
        String region = str(b, "region", pages.regions().get(0));
        if (!pages.regions().contains(region)) {
            throw new IllegalArgumentException("unknown region " + region);
        }
        String sku = str(b, "sku", null);
        if (sku == null) {
            throw new IllegalArgumentException("sku is required");
        }
        int qty = (int) whole(b, "qty", 1);
        long shown = whole(b, "shownPriceMinor", -1);
        if (shown <= 0) {
            throw new IllegalArgumentException("shownPriceMinor (the price the page showed) is required");
        }
        CheckoutService.Outcome o = checkout.checkout(region, sku, qty, shown, clock.getAsLong());
        EXTRA.get().put("region", region);
        EXTRA.get().put("checkout", o.result().name());
        int status = switch (o.result()) {
            case CHARGED -> 200;
            case PRICE_CHANGED, OUT_OF_STOCK -> 409;
            case READ_ONLY, PRICE_UNAVAILABLE -> 503;
        };
        send(ex, status, o.toMap());
    }

    private void prices(HttpExchange ex, String method) throws IOException {
        if (!method.equals("POST")) {
            send(ex, 405, error("use POST"));
            return;
        }
        Map<String, Object> b = Json.parseObject(body(ex));
        String sku = str(b, "sku", null);
        long price = whole(b, "priceMinor", -1);
        if (sku == null || price <= 0) {
            throw new IllegalArgumentException("sku and priceMinor > 0 are required");
        }
        pages.backends().setPrice(sku, price);
        send(ex, 200, Map.of("sku", sku, "priceMinor", price));
    }

    private void stock(HttpExchange ex, String method) throws IOException {
        if (!method.equals("POST")) {
            send(ex, 405, error("use POST"));
            return;
        }
        Map<String, Object> b = Json.parseObject(body(ex));
        String sku = str(b, "sku", null);
        long units = whole(b, "units", -1);
        if (sku == null || units < 0) {
            throw new IllegalArgumentException("sku and units >= 0 are required");
        }
        pages.backends().setStock(sku, (int) units);
        send(ex, 200, Map.of("sku", sku, "units", units));
    }

    private void brownout(HttpExchange ex, String method) throws IOException {
        if (method.equals("GET")) {
            send(ex, 200, brownoutView());
            return;
        }
        if (!method.equals("POST")) {
            send(ex, 405, error("use GET or POST"));
            return;
        }
        Map<String, Object> b = Json.parseObject(body(ex));
        String region = str(b, "region", null);
        if (region == null || !pages.regions().contains(region)) {
            throw new IllegalArgumentException("region must be one of " + pages.regions());
        }
        Object level = b.get("level");
        if (level == null || "auto".equals(level)) {
            pages.controller(region).override(null);
        } else if (level instanceof Long l) {
            pages.controller(region).override(l.intValue());
        } else {
            throw new IllegalArgumentException("level must be 0 to 3 or \"auto\"");
        }
        send(ex, 200, brownoutView());
    }

    private Map<String, Object> brownoutView() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("levels", Levels.describe());
        Map<String, Object> regions = new LinkedHashMap<>();
        for (String r : pages.regions()) {
            BrownoutController c = pages.controller(r);
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("level", pages.level(r));
            v.put("mode", c.overridden() != null ? "manual" : cfg.brownout ? "auto" : "off");
            BrownoutController.Window w = c.lastWindow();
            v.put("lastWindow", Map.of("pages", w.pages(), "errorRate", Math.round(w.errorRate() * 10_000) / 10_000.0,
                    "p95Ms", w.p95Micros() / 1000.0));
            v.put("changes", c.changes());
            v.put("dwellMs", c.dwellMicros() / 1000);
            List<Object> hist = new ArrayList<>();
            List<BrownoutController.Change> all = c.history();
            for (BrownoutController.Change ch : all.subList(Math.max(0, all.size() - 10), all.size())) {
                hist.add(Map.of("atS", ch.atMicros() / 1e6, "from", ch.from(), "to", ch.to(), "reason", ch.reason()));
            }
            v.put("recentChanges", hist);
            v.put("writable", pages.writable(r));
            regions.put(r, v);
        }
        out.put("regions", regions);
        return out;
    }

    private void flags(HttpExchange ex, String method) throws IOException {
        switch (method) {
            case "GET" -> send(ex, 200, Map.of("flags", pages.flags().snapshot()));
            case "DELETE" -> {
                pages.flags().clear();
                send(ex, 200, Map.of("flags", pages.flags().snapshot()));
            }
            case "POST" -> {
                Map<String, Object> b = Json.parseObject(body(ex));
                Dependency d = Dependency.of(str(b, "dependency", ""));
                String region = str(b, "region", null);
                if (region != null && !pages.regions().contains(region)) {
                    throw new IllegalArgumentException("unknown region " + region);
                }
                Object enabled = b.get("enabled");
                if (!(enabled instanceof Boolean e)) {
                    throw new IllegalArgumentException("enabled must be true or false");
                }
                pages.flags().set(d, region, e);
                send(ex, 200, Map.of("flags", pages.flags().snapshot()));
            }
            default -> send(ex, 405, error("use GET, POST or DELETE"));
        }
    }

    private Map<String, Object> breakersView() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Breaker b : pages.breakers().all()) {
            out.put(b.key(), Map.of("state", b.state().name(), "opens", b.opens(), "refused", b.refused()));
        }
        return Map.of("granularity", cfg.breakerGranularity.name(), "breakers", out);
    }

    private void faults(HttpExchange ex, String method) throws IOException {
        switch (method) {
            case "GET" -> send(ex, 200, Map.of("faults", pages.backends().faults().describe(), "nowS",
                    clock.getAsLong() / 1e6));
            case "DELETE" -> {
                pages.backends().faults().clear();
                send(ex, 200, Map.of("faults", List.of()));
            }
            case "POST" -> {
                Map<String, Object> b = Json.parseObject(body(ex));
                Dependency d = Dependency.of(str(b, "dependency", ""));
                String region = str(b, "region", null);
                if (region != null && !pages.regions().contains(region)) {
                    throw new IllegalArgumentException("unknown region " + region);
                }
                int shard = (int) whole(b, "shard", -1);
                if (shard >= cfg.shards) {
                    throw new IllegalArgumentException("shard must be below " + cfg.shards);
                }
                long seconds = whole(b, "seconds", 300);
                if (seconds < 1 || seconds > 86_400) {
                    throw new IllegalArgumentException("seconds must be 1 to 86400");
                }
                long now = clock.getAsLong();
                long to = now + seconds * 1_000_000L;
                String mode = str(b, "mode", "hang");
                Fault f = switch (mode) {
                    case "hang" -> new Fault(region, d, shard, now, to, 0, 0, true);
                    case "errors" -> {
                        double rate = b.get("errorRate") == null ? 1.0 : ((Number) b.get("errorRate")).doubleValue();
                        if (rate < 0 || rate > 1) {
                            throw new IllegalArgumentException("errorRate must be 0 to 1");
                        }
                        yield new Fault(region, d, shard, now, to, 0, rate, false);
                    }
                    case "slow" -> {
                        double add = b.get("addMs") == null ? 50 : ((Number) b.get("addMs")).doubleValue();
                        if (add < 0 || add > 60_000) {
                            throw new IllegalArgumentException("addMs must be 0 to 60000");
                        }
                        yield new Fault(region, d, shard, now, to, Math.round(add * 1000), 0, false);
                    }
                    default -> throw new IllegalArgumentException("mode must be hang, errors or slow");
                };
                pages.backends().faults().add(f);
                send(ex, 201, Map.of("fault", f.describe(), "nowS", now / 1e6));
            }
            default -> send(ex, 405, error("use GET, POST or DELETE"));
        }
    }

    @SuppressWarnings("unchecked")
    private void routes(HttpExchange ex, String method) throws IOException {
        switch (method) {
            case "GET" -> send(ex, 200, Map.of("routes", router.table()));
            case "DELETE" -> {
                router.reset();
                send(ex, 200, Map.of("routes", router.table()));
            }
            case "POST" -> {
                Map<String, Object> b = Json.parseObject(body(ex));
                String from = str(b, "from", null);
                if (!(b.get("to") instanceof Map<?, ?> to)) {
                    throw new IllegalArgumentException("to must be an object of region to weight");
                }
                Map<String, Double> targets = new LinkedHashMap<>();
                ((Map<String, Object>) to).forEach((k, v) -> targets.put(k, ((Number) v).doubleValue()));
                router.evacuate(from, targets);
                send(ex, 200, Map.of("routes", router.table()));
            }
            default -> send(ex, 405, error("use GET, POST or DELETE"));
        }
    }

    private Map<String, Object> dependenciesView() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Dependency d : Dependency.values()) {
            DependencySpec s = cfg.spec(d);
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("criticality", d.criticality().name().toLowerCase(java.util.Locale.ROOT));
            v.put("timeoutMs", s.timeoutMicros() / 1000.0);
            v.put("revenueShare", d.revenueShare());
            if (s.staleBoundMicros() > 0) {
                v.put("staleBoundS", s.staleBoundMicros() / 1_000_000);
            }
            v.put("fallback", d.fallback());
            out.put(d.label(), v);
        }
        return Map.of("budgetMs", cfg.budgetMicros / 1000.0, "dependencies", out);
    }

    private void metricsEndpoint(HttpExchange ex, String method) throws IOException {
        if (!method.equals("GET")) {
            send(ex, 405, error("use GET"));
            return;
        }
        byte[] bytes = metrics.scrape().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
        STATUS.set(200);
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> m = new LinkedHashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
        if (raw == null || raw.isEmpty()) {
            return m;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                m.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return m;
    }

    private static String body(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] b = in.readNBytes(64 * 1024 + 1);
            if (b.length > 64 * 1024) {
                throw new IllegalArgumentException("body too large");
            }
            return new String(b, StandardCharsets.UTF_8);
        }
    }

    private static String str(Map<String, Object> b, String key, String dflt) {
        Object v = b.get(key);
        if (v == null) {
            return dflt;
        }
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException(key + " must be a string");
        }
        return s;
    }

    private static long whole(Map<String, Object> b, String key, long dflt) {
        Object v = b.get(key);
        if (v == null) {
            return dflt;
        }
        if (!(v instanceof Long l)) {
            throw new IllegalArgumentException(key + " must be a whole number");
        }
        return l;
    }

    private static Map<String, Object> error(String message) {
        return Map.of("error", message);
    }

    private static void send(HttpExchange ex, int status, Object body) throws IOException {
        byte[] bytes = Json.write(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        STATUS.set(status);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** @return the backends (for tests) */
    Backends backends() {
        return pages.backends();
    }
}
