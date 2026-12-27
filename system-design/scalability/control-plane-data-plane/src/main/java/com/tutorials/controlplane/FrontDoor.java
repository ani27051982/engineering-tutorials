package com.tutorials.controlplane;

import com.tutorials.controlplane.data.DataGateway;
import com.tutorials.controlplane.http.Http;
import com.tutorials.controlplane.support.Json;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Plays the load balancer in front of the data servers: one address for the customers, one server
 * after the other, and the next one if a server is away or not ready.
 *
 * @author Animesh Kumar Dubey
 */
public final class FrontDoor {

    private final HttpClient http;
    private final Duration timeout;
    private final Supplier<List<String>> servers;
    private final AtomicLong turn = new AtomicLong();

    /**
     * Creates the balancer.
     *
     * @param servers   addresses of the data servers that exist now
     * @param timeoutMs how long to wait for one of them
     */
    public FrontDoor(Supplier<List<String>> servers, long timeoutMs) {
        this.http = Http.client(timeoutMs);
        this.timeout = Duration.ofMillis(timeoutMs);
        this.servers = servers;
    }

    /**
     * Passes a request on.
     *
     * @param request the request
     * @return the answer of the first server that has one
     */
    public Http.Reply handle(Http.Request request) {
        // The gateways know no path with other characters, so there is nobody to ask.
        if (!request.path().matches("[A-Za-z0-9/_-]{1,200}")) {
            return failed(404, "no_route", "there is nothing at this path");
        }
        // Nor is there anybody for other methods. The client in here even refuses to send some of them.
        if (!DataGateway.METHODS.contains(request.method())) {
            return failed(405, "method", "use GET, POST, PUT or DELETE");
        }
        long start = turn.getAndIncrement();
        Set<String> asked = new HashSet<>();
        // The list is read again before each try: a server that restarts comes back at a new address.
        for (String address = next(start, asked); address != null; address = next(start, asked)) {
            try {
                Http.Reply reply = forward(address, request);
                // This server has just started without any settings. The request was not worked on.
                if (reply.status() != 503 || !reply.text().contains("\"not_ready\"")) {
                    return reply;
                }
            } catch (ConnectException e) {
                continue;
            } catch (IOException e) {
                // The connection broke. A read may go to the next server. An order may have been taken.
                if (!request.method().equals("GET")) {
                    return failed(502, "broken", "the server stopped while it worked on this request");
                }
            }
        }
        return failed(503, "no_server", "no server is ready");
    }

    /** The next server that this request has not asked yet, or null if it has asked all that exist now. */
    private String next(long start, Set<String> asked) {
        List<String> now = servers.get();
        for (int i = 0; i < now.size(); i++) {
            String address = now.get((int) ((start + i) % now.size()));
            if (asked.add(address)) {
                return address;
            }
        }
        return null;
    }

    private static Http.Reply failed(int status, String reason, String text) {
        Http.Reply reply = Http.Reply.json(status, Json.map("reason", reason, "error", text));
        return status == 503 ? new Http.Reply(status, reply.type(), reply.body(), Map.of("Retry-After", "1")) : reply;
    }

    private Http.Reply forward(String address, Http.Request request) throws IOException {
        String target = request.path() + (request.query().isEmpty() ? "" : "?" + request.query());
        HttpRequest.Builder out = HttpRequest.newBuilder(URI.create("http://" + address + target)).timeout(timeout)
                .method(request.method(), HttpRequest.BodyPublishers.ofByteArray(request.body()));
        for (String name : List.of("Authorization", "X-Request-Id")) {
            if (request.header(name) != null) {
                out.header(name, request.header(name));
            }
        }
        HttpResponse<byte[]> r = Http.send(http, out.build());
        Map<String, String> headers = new HashMap<>();
        for (String name : List.of("X-Request-Id", "X-Settings-Version", "Retry-After")) {
            r.headers().firstValue(name).ifPresent(v -> headers.put(name, v));
        }
        return new Http.Reply(r.statusCode(), r.headers().firstValue("Content-Type").orElse("text/plain"), r.body(),
                headers);
    }
}
