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
import com.tutorials.eventsourcing.projection.AccountSummary;
import com.tutorials.eventsourcing.projection.AccountSummaryProjection;
import com.tutorials.eventsourcing.store.ConcurrencyException;
import com.tutorials.eventsourcing.store.EventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
 * version returns 409. Responses carry the new version as an {@code ETag}.
 *
 * <p>Queries (read side, served from {@link AccountSummaryProjection}, never from
 * the aggregate):
 * <ul>
 *   <li>{@code GET /accounts} - every summary</li>
 *   <li>{@code GET /accounts/{id}} - one summary or 404</li>
 *   <li>{@code GET /accounts/{id}/events} - the raw event stream (audit view)</li>
 * </ul>
 *
 * <p>Status codes: 400 bad input, 404 unknown account, 409 conflict or duplicate,
 * 422 business rule (insufficient funds).
 *
 * @author Animesh Kumar Dubey
 */
public final class BankHttpServer {

    private final HttpServer server;
    private final ExecutorService executor;
    private final CommandHandler commands;
    private final AccountSummaryProjection queries;
    private final EventStore store;

    /**
     * Creates and binds (but does not start) the server.
     *
     * @param port     TCP port on 127.0.0.1; 0 picks a free one
     * @param commands write side
     * @param queries  read side
     * @param store    used only by the audit endpoint
     * @throws IOException if the port cannot be bound
     */
    public BankHttpServer(int port, CommandHandler commands, AccountSummaryProjection queries, EventStore store)
            throws IOException {
        this.commands = commands;
        this.queries = queries;
        this.store = store;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.executor = Executors.newFixedThreadPool(8);
        server.setExecutor(executor);
        server.createContext("/accounts", this::route);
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

    private void route(HttpExchange exchange) throws IOException {
        try (exchange) {
            String[] parts = exchange.getRequestURI().getPath().replaceAll("/+$", "").split("/");
            // parts: ["", "accounts", id?, action?]
            String method = exchange.getRequestMethod();
            try {
                if (parts.length == 2 && method.equals("POST")) {
                    open(exchange);
                } else if (parts.length == 2 && method.equals("GET")) {
                    send(exchange, 200, queries.all().stream().map(BankHttpServer::summaryJson).toList());
                } else if (parts.length == 3 && method.equals("GET")) {
                    var summary = queries.find(parts[2]);
                    if (summary.isPresent()) {
                        exchange.getResponseHeaders().set("ETag", quote(summary.get().version()));
                        send(exchange, 200, summaryJson(summary.get()));
                    } else {
                        send(exchange, 404, error("no such account"));
                    }
                } else if (parts.length == 4 && method.equals("GET") && parts[3].equals("events")) {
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
            }
        }
    }

    private void open(HttpExchange exchange) throws IOException {
        Map<String, Object> body = Json.parseObject(readBody(exchange));
        String id = requireString(body, "accountId");
        CommandResult result = commands.handle(new Command.OpenAccount(id, requireString(body, "owner")));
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
        respondWithResult(exchange, 200, commands.handle(command));
    }

    private void respondWithResult(HttpExchange exchange, int status, CommandResult result) throws IOException {
        exchange.getResponseHeaders().set("ETag", quote(result.newVersion()));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("accountId", result.accountId());
        body.put("version", result.newVersion());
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
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void send(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = Json.write(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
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
        }
        return m;
    }
}
