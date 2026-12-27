package com.tutorials.controlplane.data;

import com.tutorials.controlplane.http.Http;
import com.tutorials.controlplane.settings.Backend;
import com.tutorials.controlplane.settings.Route;
import com.tutorials.controlplane.support.Buckets;
import com.tutorials.controlplane.support.Hashing;
import com.tutorials.controlplane.support.Json;
import com.tutorials.controlplane.support.TimeSource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The request path of a data server. Everything that it needs is in its own memory. There is no
 * call to the control plane or to the object store in this class, and no way to add one by
 * accident: it knows neither of them.
 *
 * @author Animesh Kumar Dubey
 */
public final class DataGateway {

    /** Longest body of a request, in bytes. */
    public static final int MAX_BODY = 16 << 10;

    /** The methods that a route can have. */
    public static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "DELETE");

    /** A request that ends here, with a status and a reason. */
    private static final class Stop extends Exception {
        private static final long serialVersionUID = 1L;
        private final int status;
        private final String reason;

        Stop(int status, String reason, String text) {
            super(text);
            this.status = status;
            this.reason = reason;
        }
    }

    /** What a request has found out about itself so far, for its log line. */
    private static final class Trace {
        private String customer = "";
        private String plan = "";
        private String route = "none";
        private String address = "";
        private String reason = "ok";
    }

    private final Supplier<Live> settings;
    private final Supplier<Set<String>> stopped;
    private final BackendCaller backends;
    private final HopSigner signer;
    private final TimeSource clock;
    private final Supplier<String> ids;
    private final Consumer<String> log;
    private final long timeoutMs;
    private final Buckets buckets;
    private final Map<String, Breaker> breakers = new ConcurrentHashMap<>();
    private final AtomicLong turn = new AtomicLong();
    private final Map<String, Long> answers = new TreeMap<>();
    private long countedVersion;
    private long requests;
    private long failed;
    private long turnedAway;

    /**
     * Creates the gateway.
     *
     * @param settings  the settings in use, or null while there are none
     * @param stopped   hashes of the keys that must not be accepted any more
     * @param backends  brings calls to the backends
     * @param signer    signs them
     * @param clock     for limits, breakers and the end of keys
     * @param ids       new random texts for request ids and one-time numbers
     * @param log       receives one line of JSON per request. No key ever gets into it
     * @param timeoutMs longest time for one request, all attempts together
     */
    public DataGateway(Supplier<Live> settings, Supplier<Set<String>> stopped, BackendCaller backends,
                       HopSigner signer, TimeSource clock, Supplier<String> ids, Consumer<String> log,
                       long timeoutMs) {
        this.settings = settings;
        this.stopped = stopped;
        this.backends = backends;
        this.signer = signer;
        this.clock = clock;
        this.ids = ids;
        this.log = log;
        this.timeoutMs = timeoutMs;
        this.buckets = new Buckets(clock);
    }

    /**
     * Answers a request.
     *
     * @param request the request
     * @return the answer
     */
    public Http.Reply handle(Http.Request request) {
        long began = clock.nowMs();
        // Read once. If a new version arrives now, this request does not see it.
        Live live = settings.get();
        Trace trace = new Trace();
        String sentId = request.header("X-Request-Id");
        String id = sentId != null && sentId.matches("[A-Za-z0-9._-]{1,64}") ? sentId : ids.get();
        Http.Reply reply;
        try {
            reply = forward(live, request, id, began, trace);
        } catch (Stop stop) {
            trace.reason = stop.reason;
            reply = Http.Reply.json(stop.status, Json.map("reason", stop.reason, "error", stop.getMessage(),
                    "requestId", id));
        } catch (RuntimeException e) {
            // A bug, perhaps one that only the new settings bring out. It must be counted and logged like any other
            // failure, or the rollout controller takes the new settings for good.
            trace.reason = "internal";
            log.accept(Json.write(Json.map("msg", "bug", "requestId", id, "error", e.toString())));
            reply = Http.Reply.json(500, Json.map("reason", "internal", "error", "internal error", "requestId", id));
        }
        long version = live == null ? 0 : live.version();
        count(version, trace.route, reply.status());
        log.accept(Json.write(Json.map("msg", "request", "requestId", id, "method", request.method(), "path",
                request.path(), "customer", trace.customer, "route", trace.route, "server", trace.address, "settings",
                version, "status", reply.status(), "reason", trace.reason, "ms", clock.nowMs() - began)));
        Map<String, String> headers = new HashMap<>(Map.of("X-Request-Id", id, "X-Settings-Version",
                Long.toString(version)));
        if (reply.status() == 429 || reply.status() == 503) {
            headers.put("Retry-After", "1");
        }
        return new Http.Reply(reply.status(), reply.type(), reply.body(), headers);
    }

    private synchronized void count(long version, String route, int status) {
        answers.merge("route=\"" + route + "\",status=\"" + status + "\"", 1L, Long::sum);
        // The report is about one version of the settings, so a new version starts at zero. A request that was
        // still on its way with the old one does not count.
        if (version > countedVersion) {
            countedVersion = version;
            requests = 0;
            failed = 0;
            turnedAway = 0;
        }
        if (version == countedVersion) {
            requests++;
            // Wrong keys and floods are mostly the caller's doing, but settings without a customer or with a wrong
            // limit look just the same. So they have a number of their own.
            boolean away = status == 401 || status == 429;
            turnedAway += away ? 1 : 0;
            failed += status >= 400 && !away ? 1 : 0;
        }
    }

    private Http.Reply forward(Live live, Http.Request request, String id, long began, Trace trace) throws Stop {
        if (live == null) {
            throw new Stop(503, "not_ready", "this server has no settings yet");
        }
        if (!METHODS.contains(request.method())) {
            throw new Stop(405, "method", "use GET, POST, PUT or DELETE");
        }
        // Who is calling? Only the key says so, never a header or the body.
        String key = request.bearer();
        String hash = key == null ? "" : Hashing.sha256Hex(key);
        Live.Owner owner = live.owner(hash);
        if (owner == null) {
            throw new Stop(401, "key", "a customer key is needed");
        }
        trace.customer = owner.customer().name();
        trace.plan = owner.customer().plan();
        if (stopped.get().contains(hash)) {
            throw new Stop(401, "key_stopped", "this key was stopped");
        }
        if (!owner.key().validAt(began)) {
            throw new Stop(401, "key_expired", "this key has ended");
        }
        if (!buckets.take(trace.customer, owner.customer().perSecond())) {
            throw new Stop(429, "too_many_requests", "at most " + owner.customer().perSecond()
                    + " requests per second");
        }
        if (request.body().length > MAX_BODY) {
            throw new Stop(413, "too_large", "the body may have " + MAX_BODY + " bytes");
        }
        // No dots, no percent signs: the backend must see the same path that the route was chosen for.
        Route route = request.path().matches("[A-Za-z0-9/_-]{1,200}") ? live.route(request.path()) : null;
        Backend backend = route == null ? null : live.backend(route.backend());
        if (backend == null) {
            throw new Stop(404, "no_route", "there is nothing at this path");
        }
        trace.route = route.prefix();
        return call(live, backend, request, id, began, trace);
    }

    private Http.Reply call(Live live, Backend backend, Http.Request request, String id, long began, Trace trace)
            throws Stop {
        String target = request.path() + (request.query().isEmpty() ? "" : "?" + request.query());
        List<String> addresses = backend.addresses();
        int start = (int) (turn.getAndIncrement() % addresses.size());
        String error = "no_server";
        for (int i = 0; i < addresses.size(); i++) {
            String address = addresses.get((start + i) % addresses.size());
            Breaker breaker = breakers.computeIfAbsent(address, a -> new Breaker());
            long now = clock.nowMs();
            if (now - began >= timeoutMs) {
                throw new Stop(504, "timeout", "the service did not answer in time");
            }
            if (!breaker.allows(now)) {
                continue;
            }
            trace.address = address;
            // Every attempt is a call of its own, with its own time and number.
            HopSigner.Call call = new HopSigner.Call(backend.name(), address, request.method(), target, trace.customer,
                    trace.plan, String.join(",", live.features()), id, live.version(), now, ids.get(), request.body());
            try {
                Http.Reply reply = backends.call(address, call, signer.sign(call), timeoutMs - (now - began));
                breaker.done(reply.status() < 500, clock.nowMs());
                return reply;
            } catch (BackendCaller.Failed e) {
                breaker.done(false, clock.nowMs());
                if (e.why() == BackendCaller.Why.TIMEOUT) {
                    throw new Stop(504, "timeout", "the service did not answer in time");
                }
                // A request that may have arrived is only sent again if it changes nothing.
                if (e.why() == BackendCaller.Why.BROKEN && !request.method().equals("GET")) {
                    throw new Stop(502, "broken", "the service stopped while it worked on this request");
                }
                error = "no_answer";
            }
        }
        throw new Stop(503, error, "the service behind this path does not answer");
    }

    /**
     * Drops the breakers of servers that are gone from the settings, so that the map does not grow for ever.
     *
     * @param live the settings in use
     */
    public void forgetOldServers(Live live) {
        breakers.keySet().removeIf(address -> live.file().settings().backends().stream()
                .noneMatch(b -> b.addresses().contains(address)));
    }

    /** @return answers so far, by the labels {@code route} and {@code status} */
    public synchronized Map<String, Long> answers() {
        return new TreeMap<>(answers);
    }

    /**
     * What happened with the settings in use now.
     *
     * @return requests answered with them, how many of these failed, and how many were turned away (401 or 429)
     */
    public synchronized long[] sinceLastChange() {
        Live live = settings.get();
        // No request has come since the settings changed: the counts still belong to the version before.
        return (live == null ? 0 : live.version()) == countedVersion ? new long[] {requests, failed, turnedAway}
                : new long[3];
    }

    /** @return addresses of the backend servers that get no requests at the moment */
    public List<String> openBreakers() {
        return breakers.entrySet().stream().filter(e -> e.getValue().open()).map(Map.Entry::getKey).sorted().toList();
    }
}
