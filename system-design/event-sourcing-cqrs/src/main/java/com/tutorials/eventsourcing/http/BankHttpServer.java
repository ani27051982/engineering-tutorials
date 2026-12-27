package com.tutorials.eventsourcing.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.eventsourcing.command.Command;
import com.tutorials.eventsourcing.command.CommandHandler;
import com.tutorials.eventsourcing.command.CommandResult;
import com.tutorials.eventsourcing.domain.AccountEvent;
import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.DomainException;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.domain.MoneyWithdrawn;
import com.tutorials.eventsourcing.domain.TransferCreditCancelled;
import com.tutorials.eventsourcing.domain.TransferCredited;
import com.tutorials.eventsourcing.domain.TransferDebited;
import com.tutorials.eventsourcing.domain.TransferRefunded;
import com.tutorials.eventsourcing.metrics.Counter;
import com.tutorials.eventsourcing.metrics.Metrics;
import com.tutorials.eventsourcing.projection.AccountQueries;
import com.tutorials.eventsourcing.projection.AccountSummary;
import com.tutorials.eventsourcing.store.ConcurrencyException;
import com.tutorials.eventsourcing.store.EventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * HTTP API with separate command and query endpoints (CQRS made visible).
 *
 * <p>Commands (write side, go through {@link CommandHandler}):
 * <ul>
 *   <li>{@code POST /accounts} body {@code {"accountId":"a1","owner":"Ada"}} -> 201</li>
 *   <li>{@code POST /accounts/{id}/deposits} body {@code {"amountCents":500}} -> 200</li>
 *   <li>{@code POST /accounts/{id}/withdrawals} body {@code {"amountCents":200}} -> 200</li>
 * </ul>
 * Commands accept an optional {@code If-Match: "<version>"} header; a stale
 * version returns 409. Responses carry the new version as an {@code ETag} and the
 * global position of the last event written as {@code X-Position} (also {@code position}
 * in the body).
 *
 * <p>Queries (read side, served from the read model, never from the aggregate):
 * <ul>
 *   <li>{@code GET /accounts} - every summary</li>
 *   <li>{@code GET /accounts/{id}} - one summary or 404</li>
 *   <li>{@code GET /accounts/{id}?minPosition=42&timeoutMs=500} - read-your-writes: wait
 *       until the read model has applied position 42 (from the client's own command), at
 *       most {@code timeoutMs} (default 2000, at most 10000); 504 if it does not get there
 *       in time. Without {@code minPosition} the read is eventually consistent and may be
 *       stale.</li>
 *   <li>{@code GET /accounts/{id}/events} - the raw event stream (audit view), the one
 *       query that is read from the event store</li>
 *   <li>{@code GET /metrics} - Prometheus text: commands, conflicts, events appended,
 *       projection lag, command latency histogram</li>
 * </ul>
 * Read-model responses carry {@code X-Projection-Position}, the position the read model has
 * reached. Every response carries {@code X-Request-Id} (the caller's or a new one) and
 * every request writes one JSON log line with it.
 *
 * <p>Status codes: 400 bad input, 404 unknown account or route, 409 conflict or duplicate,
 * 413 body too large, 422 business rule (insufficient funds), 500 unexpected error, 503 too
 * many reads are already waiting, 504 read model did not reach {@code minPosition}.
 *
 * <p>One fixed pool of 16 threads serves everything. A client could occupy all
 * of them by waiting for a position that never comes or by sending a body very slowly, so
 * at most {@link #MAX_WAITING_READS} requests may wait and a request must arrive within
 * 10 seconds.
 *
 * @author Animesh Kumar Dubey
 */
public final class BankHttpServer {

    /** Threads that serve requests. */
    static final int THREADS = 16;
    /** Reads that may wait for {@code minPosition} at once; the other threads stay free for commands. */
    public static final int MAX_WAITING_READS = 8;
    /** Largest request body; the commands of this API need well under 1 KB. */
    static final int MAX_BODY_BYTES = 64 * 1024;
    /** A request, body included, must have arrived within this time or its connection is closed. */
    static final int MAX_REQUEST_SECONDS = 10;

    static {
        // The JDK server sends headers and body in two writes; with Nagle's algorithm on,
        // the second waits for the client's delayed ACK (about 40 ms per request).
        if (System.getProperty("sun.net.httpserver.nodelay") == null) {
            System.setProperty("sun.net.httpserver.nodelay", "true");
        }
        // Off by default in the JDK server: half a body would hold a thread for ever.
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) {
            System.setProperty("sun.net.httpserver.maxReqTime", Integer.toString(MAX_REQUEST_SECONDS));
        }
    }

    /** Longest read-your-writes wait a client may ask for. */
    static final Duration MAX_WAIT = Duration.ofSeconds(10);
    /** Read-your-writes wait when the client sends {@code minPosition} without {@code timeoutMs}. */
    static final Duration DEFAULT_WAIT = Duration.ofSeconds(2);

    private static final String ACCOUNT_ID = "[A-Za-z0-9][A-Za-z0-9._-]{0,63}";
    private static final String CONFLICT_HELP =
            "Optimistic concurrency conflicts: retried by the handler or returned to the client";

    private final HttpServer server;
    private final ExecutorService executor;
    private final CommandHandler commands;
    private final AccountQueries queries;
    private final EventStore store;
    private final Metrics metrics;
    private final Consumer<String> log;
    private final Clock clock;
    private final AtomicLong requestIds = new AtomicLong();
    private final Semaphore waitingReads = new Semaphore(MAX_WAITING_READS);
    private final Counter eventsAppended;
    private final Counter conflictsRetried;
    private final Counter conflictsReturned;

    /**
     * Per-request state. HttpExchange attributes are NOT per request on JDK 21: they
     * live in the shared HttpContext, so two concurrent requests would overwrite each
     * other's start time. Each request is handled start to finish on one executor thread,
     * so a ThreadLocal is safe.
     */
    private static final class RequestState {
        final long started = System.nanoTime();
        String requestId;
        String op = "other";
        Integer status;
        String failure;
    }

    private final ThreadLocal<RequestState> current = new ThreadLocal<>();

    /**
     * Creates and binds (but does not start) the server, with its own metrics and no log.
     *
     * @param port     TCP port on 127.0.0.1; 0 picks a free one
     * @param commands write side
     * @param queries  read side
     * @param store    the event store (audit endpoint, head position for the lag gauge)
     * @throws IOException if the port cannot be bound
     */
    public BankHttpServer(int port, CommandHandler commands, AccountQueries queries, EventStore store)
            throws IOException {
        this(port, commands, queries, store, new Metrics(), line -> { }, Clock.systemUTC());
    }

    /**
     * Creates and binds (but does not start) the server.
     *
     * @param port     TCP port on 127.0.0.1; 0 picks a free one
     * @param commands write side
     * @param queries  read side
     * @param store    the event store
     * @param metrics  registry served at {@code /metrics} (the application may add gauges)
     * @param log      receives one JSON line per request
     * @param clock    timestamps of log lines
     * @throws IOException if the port cannot be bound
     */
    public BankHttpServer(int port, CommandHandler commands, AccountQueries queries, EventStore store,
                          Metrics metrics, Consumer<String> log, Clock clock) throws IOException {
        this.commands = commands;
        this.queries = queries;
        this.store = store;
        this.metrics = metrics;
        this.log = log;
        this.clock = clock;
        this.eventsAppended = metrics.counter("es_events_appended_total", "Events appended by commands");
        this.conflictsRetried = metrics.counter("es_command_conflicts_total", CONFLICT_HELP, "outcome", "retried");
        this.conflictsReturned = metrics.counter("es_command_conflicts_total", CONFLICT_HELP, "outcome", "returned");
        metrics.gauge("es_projection_lag_events", "Events in the store not yet applied to the read model",
                () -> Math.max(0, store.headPosition() - queries.lastPosition()));
        metrics.gauge("es_projection_position", "Global position the read model has applied",
                () -> queries.lastPosition());
        metrics.gauge("es_store_head_position", "Newest global position readers can see",
                () -> store.headPosition());
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.executor = Executors.newFixedThreadPool(THREADS);
        server.setExecutor(executor);
        server.createContext("/", this::route); // unknown paths too: they get our 404, id and log line
    }

    /** Starts accepting requests on a background thread pool. */
    public void start() {
        server.start();
    }

    /** Stops the server immediately and releases its threads. */
    public void stop() {
        server.stop(0);
        executor.shutdownNow();
    }

    /** @return the bound port (useful when constructed with port 0) */
    public int port() {
        return server.getAddress().getPort();
    }

    /** @return the metrics registry served at {@code /metrics} */
    public Metrics metrics() {
        return metrics;
    }

    private void route(HttpExchange exchange) throws IOException {
        RequestState state = new RequestState();
        current.set(state);
        String requestId = exchange.getRequestHeaders().getFirst("X-Request-Id");
        if (requestId == null || !requestId.matches("[A-Za-z0-9._-]{1,64}")) {
            requestId = String.format("req-%06d", requestIds.incrementAndGet());
        }
        state.requestId = requestId;
        exchange.getResponseHeaders().set("X-Request-Id", requestId);
        try (exchange) {
            handle(exchange);
        } finally {
            if (state.status == null) {
                observe(exchange, 500); // an unexpected exception: no response was written
            }
            current.remove();
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        // Without the look-behind a path of many slashes takes quadratic time: 60,000 of them, 20 s.
        String[] parts = exchange.getRequestURI().getPath().replaceAll("(?<!/)/+$", "").split("/");
        // parts: ["", "accounts", id?, action?]
        String method = exchange.getRequestMethod();
        try {
            if (parts.length == 2 && parts[1].equals("metrics") && method.equals("GET")) {
                current.get().op = "metrics";
                sendText(exchange, 200, metrics.scrape());
            } else if (parts.length < 2 || !parts[1].equals("accounts")) {
                send(exchange, 404, error("unknown route"));
            } else if (parts.length == 2 && method.equals("POST")) {
                open(exchange);
            } else if (parts.length == 2 && method.equals("GET")) {
                current.get().op = "query";
                if (waitForPosition(exchange)) {
                    send(exchange, 200, queries.all().stream().map(BankHttpServer::summaryJson).toList());
                }
            } else if (parts.length == 3 && method.equals("GET")) {
                current.get().op = "query";
                if (!waitForPosition(exchange)) {
                    return;
                }
                var summary = queries.find(parts[2]);
                if (summary.isPresent()) {
                    exchange.getResponseHeaders().set("ETag", quote(summary.get().version()));
                    send(exchange, 200, summaryJson(summary.get()));
                } else {
                    send(exchange, 404, error("no such account"));
                }
            } else if (parts.length == 4 && method.equals("GET") && parts[3].equals("events")) {
                current.get().op = "audit";
                List<StoredEvent> events = store.readStream(parts[2]);
                if (events.isEmpty()) {
                    send(exchange, 404, error("no such account"));
                } else {
                    send(exchange, 200, events.stream().map(BankHttpServer::eventJson).toList());
                }
            } else if (parts.length == 4 && method.equals("POST")
                    && (parts[3].equals("deposits") || parts[3].equals("withdrawals"))) {
                money(exchange, parts[2], parts[3].equals("deposits"));
            } else {
                send(exchange, 404, error("unknown route"));
            }
        } catch (IllegalArgumentException badInput) {
            send(exchange, 400, error(badInput.getMessage()));
        } catch (DomainException rejected) {
            int status = switch (rejected.reason()) {
                case NOT_FOUND -> 404;
                case ALREADY_EXISTS -> 409;
                case INVALID_ARGUMENT -> 400;
                case INSUFFICIENT_FUNDS -> 422;
            };
            send(exchange, status, error(rejected.getMessage()));
        } catch (ConcurrencyException conflict) {
            Map<String, Object> body = error(conflict.getMessage());
            body.put("currentVersion", conflict.actualVersion());
            send(exchange, 409, body);
        } catch (BodyTooLargeException tooLarge) {
            exchange.getResponseHeaders().set("Connection", "close"); // the rest of the body is not read
            send(exchange, 413, error(tooLarge.getMessage()));
        } catch (RuntimeException bug) {
            // Without an answer the client could not tell a bug from a lost connection.
            if (current.get().status != null) {
                throw bug; // an answer is already on its way
            }
            current.get().failure = bug.toString(); // for the log line, not for the client
            send(exchange, 500, error("internal error"));
        }
    }

    /**
     * Read-your-writes. Returns true when the query may run now; otherwise a 503 or 504 was sent.
     */
    private boolean waitForPosition(HttpExchange exchange) throws IOException {
        Map<String, String> params = query(exchange.getRequestURI().getRawQuery());
        String min = params.get("minPosition");
        if (min != null) {
            long position = parseLong(min, "minPosition");
            Duration timeout = params.containsKey("timeoutMs")
                    ? Duration.ofMillis(Math.max(0, parseLong(params.get("timeoutMs"), "timeoutMs")))
                    : DEFAULT_WAIT;
            if (timeout.compareTo(MAX_WAIT) > 0) {
                timeout = MAX_WAIT;
            }
            boolean reached = queries.lastPosition() >= position;
            if (!reached) {
                if (!waitingReads.tryAcquire()) {
                    countWait("refused");
                    exchange.getResponseHeaders().set("Retry-After", "1");
                    send(exchange, 503, error("too many reads are waiting for the read model"));
                    return false;
                }
                try {
                    reached = queries.awaitPosition(position, timeout);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    waitingReads.release();
                }
            }
            countWait(reached ? "reached" : "timeout");
            if (!reached) {
                Map<String, Object> body = error("read model did not reach position " + position + " within "
                        + timeout.toMillis() + " ms");
                body.put("projectionPosition", queries.lastPosition());
                exchange.getResponseHeaders().set("X-Projection-Position", Long.toString(queries.lastPosition()));
                send(exchange, 504, body);
                return false;
            }
        }
        exchange.getResponseHeaders().set("X-Projection-Position", Long.toString(queries.lastPosition()));
        return true;
    }

    private void countWait(String result) {
        metrics.counter("es_read_your_writes_waits_total", "Queries with minPosition, by result",
                "result", result).inc();
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                out.put(pair.substring(0, eq), pair.substring(eq + 1));
            }
        }
        return out;
    }

    private static long parseLong(String value, String name) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be a whole number");
        }
    }

    private void open(HttpExchange exchange) throws IOException {
        Map<String, Object> body = Json.parseObject(readBody(exchange));
        String id = requireString(body, "accountId");
        if (!id.matches(ACCOUNT_ID)) {
            // The id becomes a path segment and the Location header. Checked before the event
            // is written, because an account stored under another id could never be reached.
            throw new IllegalArgumentException("accountId must be 1 to 64 letters, digits, '.', '_' or '-',"
                    + " starting with a letter or digit");
        }
        CommandResult result = execute("open", new Command.OpenAccount(id, requireString(body, "owner")));
        exchange.getResponseHeaders().set("Location", "/accounts/" + id);
        respondWithResult(exchange, 201, result);
    }

    private void money(HttpExchange exchange, String id, boolean deposit) throws IOException {
        Map<String, Object> body = Json.parseObject(readBody(exchange));
        if (!(body.get("amountCents") instanceof Long amount)) {
            throw new IllegalArgumentException("amountCents must be a whole number");
        }
        Long expected = ifMatch(exchange);
        Command command = deposit ? new Command.Deposit(id, amount, expected) : new Command.Withdraw(id, amount, expected);
        respondWithResult(exchange, 200, execute(deposit ? "deposit" : "withdraw", command));
    }

    /** Runs a command and records its type, result, latency, conflicts and events written. */
    private CommandResult execute(String type, Command command) {
        current.get().op = type;
        long started = System.nanoTime();
        String result = "error";
        try {
            CommandResult r = commands.handle(command);
            result = "ok";
            conflictsRetried.add(r.attempts() - 1L);
            eventsAppended.add(r.events().size());
            return r;
        } catch (DomainException rejected) {
            result = "rejected";
            throw rejected;
        } catch (ConcurrencyException conflict) {
            result = "conflict";
            // The attempts before the last one were retried here, whether or not that helped.
            conflictsRetried.add(command.expectedVersion() == null ? commands.maxAttempts() - 1L : 0);
            conflictsReturned.inc();
            throw conflict;
        } finally {
            metrics.counter("es_commands_total", "Commands by type and result", "type", type, "result", result).inc();
            metrics.histogram("es_command_latency_seconds", "Command latency (load, decide, append) by type",
                    "type", type).record((System.nanoTime() - started) / 1000);
        }
    }

    private void respondWithResult(HttpExchange exchange, int status, CommandResult result) throws IOException {
        long position = result.events().isEmpty() ? store.headPosition()
                : result.events().getLast().globalPosition();
        exchange.getResponseHeaders().set("ETag", quote(result.newVersion()));
        exchange.getResponseHeaders().set("X-Position", Long.toString(position));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("accountId", result.accountId());
        body.put("version", result.newVersion());
        body.put("position", position);
        body.put("events", result.events().stream().map(e -> e.event().type()).toList());
        send(exchange, status, body);
    }

    private static Long ifMatch(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("If-Match");
        if (header == null) {
            return null;
        }
        try {
            return Long.parseLong(header.replace("\"", "").trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("If-Match must be a version number");
        }
    }

    private static String requireString(Map<String, Object> body, String field) {
        if (body.get(field) instanceof String value && !value.isBlank()) {
            return value;
        }
        throw new IllegalArgumentException(field + " is required");
    }

    private static String readBody(HttpExchange exchange) throws IOException {
        try (InputStream in = exchange.getRequestBody()) {
            byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) {
                throw new BodyTooLargeException();
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    /** The request body is larger than this API ever needs. */
    private static final class BodyTooLargeException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        BodyTooLargeException() {
            super("the body must not be larger than " + MAX_BODY_BYTES + " bytes");
        }
    }

    private void observe(HttpExchange exchange, int status) {
        RequestState state = current.get();
        state.status = status;
        long micros = (System.nanoTime() - state.started) / 1000;
        if (state.op.equals("query")) {
            metrics.histogram("es_query_latency_seconds", "Read-model query latency (including any wait)")
                    .record(micros);
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("ts", clock.instant().toString());
        line.put("level", status >= 500 ? "ERROR" : status >= 400 ? "WARN" : "INFO");
        line.put("msg", "request");
        line.put("requestId", state.requestId);
        line.put("method", exchange.getRequestMethod());
        line.put("path", exchange.getRequestURI().getPath());
        line.put("op", state.op);
        line.put("status", status);
        line.put("latencyMs", micros / 1000.0);
        if (state.failure != null) {
            line.put("error", state.failure);
        }
        log.accept(Json.write(line));
    }

    private void send(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = Json.write(body).getBytes(StandardCharsets.UTF_8);
        observe(exchange, status);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private void sendText(HttpExchange exchange, int status, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        observe(exchange, status);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static Map<String, Object> error(String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        return body;
    }

    private static String quote(long version) {
        return "\"" + version + "\"";
    }

    /**
     * JSON shape of a read-model row.
     *
     * @param s the summary
     * @return an ordered map ready for {@link Json#write}
     */
    public static Map<String, Object> summaryJson(AccountSummary s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("accountId", s.accountId());
        m.put("owner", s.owner());
        m.put("balanceCents", s.balanceCents());
        m.put("transactionCount", s.transactionCount());
        m.put("version", s.version());
        m.put("lastActivity", s.lastActivity().toString());
        return m;
    }

    /**
     * JSON shape of a stored event (also the shape used in the golden files).
     *
     * @param e the stored event
     * @return an ordered map ready for {@link Json#write}
     */
    public static Map<String, Object> eventJson(StoredEvent e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("stream", e.streamId());
        m.put("version", e.version());
        m.put("position", e.globalPosition());
        m.put("recordedAt", e.recordedAt().toString());
        m.put("type", e.event().type());
        AccountEvent event = e.event();
        switch (event) {
            case AccountOpened o -> m.put("owner", o.owner());
            case MoneyDeposited d -> m.put("amountCents", d.amountCents());
            case MoneyWithdrawn w -> m.put("amountCents", w.amountCents());
            case TransferDebited t -> {
                m.put("transferId", t.transferId());
                m.put("toAccountId", t.toAccountId());
                m.put("amountCents", t.amountCents());
            }
            case TransferCredited t -> {
                m.put("transferId", t.transferId());
                m.put("fromAccountId", t.fromAccountId());
                m.put("amountCents", t.amountCents());
            }
            case TransferCreditCancelled t -> {
                m.put("transferId", t.transferId());
                m.put("reason", t.reason());
            }
            case TransferRefunded t -> {
                m.put("transferId", t.transferId());
                m.put("amountCents", t.amountCents());
            }
        }
        return m;
    }
}
