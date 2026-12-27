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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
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
 *   <li>{@code POST /checkout}: routed like the page, re-validates price and stock; 200, 409 or
 *       503</li>
 *   <li>{@code GET|POST /brownout}, {@code GET|POST|DELETE /flags}, {@code GET /breakers},
 *       {@code GET|POST|DELETE /faults}, {@code GET|POST|DELETE /routes},
 *       {@code POST /prices}, {@code POST /stock}, {@code GET /dependencies}</li>
 *   <li>{@code GET /health}, {@code GET /metrics}</li>
 * </ul>
 * Every response carries {@code X-Request-Id}; every request writes one JSON log line with
 * the request id, and for pages the region, brownout level and degraded components.
 *
 * <p>Requests wait for one of {@code Config.httpWorkers} worker threads. That wait is part of a
 * page's budget and of its latency: a page that waited its whole budget out is failed without being
 * rendered, and the brownout controller sees the wait, which is how it notices an overload.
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
    // How long this request waited for a worker, in nanoseconds.
    private static final ThreadLocal<Long> WAITED = new ThreadLocal<>();

    /** Seconds a client may take to send a whole request before its connection is closed. */
    static final int REQUEST_SECONDS = 5;

    /** Every route, as it appears in metrics and logs; anything else is {@code other}. */
    private static final Set<String> ROUTES = Set.of("GET /health", "GET /products/{sku}", "POST /checkout",
            "POST /prices", "POST /stock", "GET /brownout", "POST /brownout", "GET /flags", "POST /flags",
            "DELETE /flags", "GET /breakers", "GET /faults", "POST /faults", "DELETE /faults", "GET /routes",
            "POST /routes", "DELETE /routes", "GET /dependencies", "GET /metrics");

    private final HttpServer server;
    private final ThreadPoolExecutor executor;
    private final Config cfg;
    private final PageService pages;
    private final CheckoutService checkout;
    private final Router router;
    private final RealCalls runner;
    private final Metrics metrics;
    private final LongSupplier clock;
    private final Consumer<String> log;
    // A client may send any id, so generated ones carry a random prefix: an id a client makes up does
    // not meet one by accident, and two runs of the service do not reuse each other's in the logs.
    private final String idPrefix = "req-" + UUID.randomUUID().toString().substring(0, 8) + "-";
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
        // The server reads a body on a worker thread and has no time limit of its own, so as many
        // clients as there are workers could block every request by never finishing theirs.
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) {
            System.setProperty("sun.net.httpserver.maxReqTime", Integer.toString(REQUEST_SECONDS));
        }
        this.cfg = pages.config();
        this.pages = pages;
        this.checkout = checkout;
        this.router = router;
        this.runner = runner;
        this.metrics = metrics;
        this.clock = clock;
        this.log = log;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.executor = new ThreadPoolExecutor(cfg.httpWorkers, cfg.httpWorkers, 0, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>());
        server.setExecutor(request -> {
            long queued = System.nanoTime();
            executor.execute(() -> {
                WAITED.set(System.nanoTime() - queued);
                request.run();
            });
        });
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

    /** @return requests waiting for a worker right now */
    public int waiting() {
        return executor.getQueue().size();
    }

    private void route(HttpExchange ex) throws IOException {
        long started = System.nanoTime();
        String requestId = requestId(ex);
        ex.getResponseHeaders().set(REQUEST_ID, requestId);
        STATUS.set(500);
        EXTRA.set(new LinkedHashMap<>());
        // Without (?<!/) the pattern starts again at every slash of a long row of them: quadratic time.
        String[] p = ex.getRequestURI().getPath().replaceAll("(?<!/)/+$", "").split("/");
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
        return idPrefix + requestIds.incrementAndGet();
    }

    /**
     * @param method HTTP method
     * @param p      path split on "/"
     * @return the route it matches, or {@code other}: a label taken from the path itself would let
     *         any client create as many metric series (each with its own histogram) as it likes
     */
    static String routeLabel(String method, String[] p) {
        String route = p.length == 3 && p[1].equals("products") ? method + " /products/{sku}"
                : p.length == 2 ? method + " /" + p[1] : "";
        return ROUTES.contains(route) ? route : "other";
    }

    private void dispatch(HttpExchange ex, String requestId, String method, String[] p) throws IOException {
        try (ex) {
            try {
                String head = p.length == 2 || p.length == 3 && p[1].equals("products") ? p[1] : "";
                switch (head) {
                    case "health" -> requireGet(ex, method, () -> Map.of("status", "ok"));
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
            } catch (IllegalArgumentException e) {
                send(ex, 400, error(e.getMessage() == null ? "bad request" : e.getMessage()));
            } catch (RuntimeException e) {
                // a defect of ours: say so instead of closing the connection without an answer
                EXTRA.get().put("error", e.toString());
                send(ex, 500, error("internal error"));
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
        String sku = validSku(p[2]);
        Map<String, String> q = query(ex);
        String home = q.getOrDefault("region", pages.regions().get(0));
        if (!pages.regions().contains(home)) {
            throw new IllegalArgumentException("unknown region " + home + "; use one of " + pages.regions());
        }
        String user = q.getOrDefault("user", "anonymous");
        String serving = servingRegion(home, user);
        long now = clock.getAsLong();
        long arrival = now - WAITED.get() / 1_000; // waiting for a worker used up part of the budget
        PageRequest req = new PageRequest(requestId, serving, sku, user);
        Page page = cfg.deadlineCheckBeforeStart && now - arrival >= cfg.budgetMicros
                ? pages.failQueued(req, arrival, now)
                : pages.render(req, arrival, now, runner, (t, r) -> r.run());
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

    private String servingRegion(String home, String user) {
        return router.route(home, Math.floorMod(Hashing.fnv(user), 10_000) / 10_000.0);
    }

    private void checkout(HttpExchange ex, String method) throws IOException {
        if (!method.equals("POST")) {
            send(ex, 405, error("use POST"));
            return;
        }
        Map<String, Object> b = Json.parseObject(body(ex));
        String home = str(b, "region", pages.regions().get(0));
        if (!pages.regions().contains(home)) {
            throw new IllegalArgumentException("unknown region " + home);
        }
        String region = servingRegion(home, str(b, "user", "anonymous")); // the same one that serves the page
        String sku = validSku(str(b, "sku", null));
        int qty = (int) whole(b, "qty", 1, 1, 100);
        long shown = whole(b, "shownPriceMinor", -1);
        if (shown <= 0) {
            throw new IllegalArgumentException("shownPriceMinor (the price the page showed) is required");
        }
        CheckoutService.Outcome o = checkout.checkout(region, sku, qty, shown, clock.getAsLong());
        EXTRA.get().put("region", region);
        EXTRA.get().put("checkout", o.result().name());
        ex.getResponseHeaders().set("X-Served-By", region);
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
        String sku = validSku(str(b, "sku", null));
        long price = whole(b, "priceMinor", -1);
        if (price <= 0) {
            throw new IllegalArgumentException("priceMinor > 0 is required");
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
        String sku = validSku(str(b, "sku", null));
        int units = (int) whole(b, "units", -1, 0, Integer.MAX_VALUE);
        pages.backends().setStock(sku, units);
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
            pages.controller(region).override(null, clock.getAsLong());
        } else if (level instanceof Long l && l >= 0 && l <= Levels.MAX) {
            pages.controller(region).override(l.intValue(), clock.getAsLong());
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
            case "GET" -> {
                long now = clock.getAsLong();
                pages.backends().faults().removeEnded(now);
                send(ex, 200, Map.of("faults", pages.backends().faults().describe(), "nowS", now / 1e6));
            }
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
                int shard = (int) whole(b, "shard", -1, -1, cfg.shards - 1); // -1: every shard
                long seconds = whole(b, "seconds", 300, 1, 86_400);
                long now = clock.getAsLong();
                long to = now + seconds * 1_000_000L;
                String mode = str(b, "mode", "hang");
                Fault f = switch (mode) {
                    case "hang" -> new Fault(region, d, shard, now, to, 0, 0, true);
                    case "errors" -> {
                        double rate = number(b, "errorRate", 1.0);
                        if (rate < 0 || rate > 1) {
                            throw new IllegalArgumentException("errorRate must be 0 to 1");
                        }
                        yield new Fault(region, d, shard, now, to, 0, rate, false);
                    }
                    case "slow" -> {
                        double add = number(b, "addMs", 50);
                        if (add < 0 || add > 60_000) {
                            throw new IllegalArgumentException("addMs must be 0 to 60000");
                        }
                        yield new Fault(region, d, shard, now, to, Math.round(add * 1000), 0, false);
                    }
                    default -> throw new IllegalArgumentException("mode must be hang, errors or slow");
                };
                pages.backends().faults().removeEnded(now);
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
                Map<String, Object> weights = (Map<String, Object>) to;
                weights.keySet().forEach(k -> targets.put(k, number(weights, k, 0)));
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

    private static long whole(Map<String, Object> b, String key, long dflt, long min, long max) {
        long v = whole(b, key, dflt);
        if (v < min || v > max) {
            throw new IllegalArgumentException(key + " must be " + min + " to " + max);
        }
        return v;
    }

    private static double number(Map<String, Object> b, String key, double dflt) {
        Object v = b.get(key);
        if (v == null) {
            return dflt;
        }
        if (!(v instanceof Number n)) {
            throw new IllegalArgumentException(key + " must be a number");
        }
        return n.doubleValue();
    }

    private static String validSku(String sku) {
        if (sku == null || !sku.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException("sku is required: 1 to 64 letters, digits, dots, dashes or underscores");
        }
        return sku;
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
