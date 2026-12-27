package com.tutorials.controlplane.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.controlplane.support.Json;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * An HTTP server on 127.0.0.1 that hands every request to one function.
 *
 * @author Animesh Kumar Dubey
 */
public final class Door implements AutoCloseable {

    static {
        // The JDK server sends headers and body in two writes. With Nagle's algorithm on, the
        // second one waits for the client's delayed ACK, about 40 ms per request.
        System.setProperty("sun.net.httpserver.nodelay", "true");
    }

    private static final System.Logger LOG = System.getLogger(Door.class.getName());

    private final HttpServer server;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final int maxBody;
    private final Function<Http.Request, Http.Reply> handler;

    /**
     * Opens the port and starts to answer.
     *
     * @param port    the port, 0 for a free one
     * @param maxBody the longest body; of a longer one the handler gets one byte more than this
     * @param handler answers the requests
     * @throws IOException if the port cannot be opened
     */
    public Door(int port, int maxBody, Function<Http.Request, Http.Reply> handler) throws IOException {
        this.maxBody = maxBody;
        this.handler = handler;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.setExecutor(workers);
        server.createContext("/", this::serve);
        server.start();
    }

    /** @return {@code 127.0.0.1:port} */
    public String address() {
        return "127.0.0.1:" + server.getAddress().getPort();
    }

    private void serve(HttpExchange ex) throws IOException {
        try (ex) {
            String query = ex.getRequestURI().getRawQuery();
            Http.Request request = new Http.Request(ex.getRequestMethod(), ex.getRequestURI().getPath(),
                    query == null ? "" : ascii(query), ex.getRequestHeaders()::getFirst,
                    ex.getRequestBody().readNBytes(maxBody + 1));
            Http.Reply reply = answer(request);
            ex.getResponseHeaders().set("Content-Type", reply.type());
            reply.headers().forEach(ex.getResponseHeaders()::set);
            // -1 means "no body" to this server, and 0 would mean "of unknown length".
            ex.sendResponseHeaders(reply.status(), reply.body().length == 0 ? -1 : reply.body().length);
            ex.getResponseBody().write(reply.body());
        }
    }

    /**
     * Other bytes than ASCII become percent signs here. Otherwise the HTTP client would do it on the next way, and the
     * receiver of a signed call would not see what was signed. The JDK server makes one character of each byte.
     */
    private static String ascii(String query) {
        StringBuilder out = new StringBuilder();
        for (char c : query.toCharArray()) {
            out.append(c < 128 ? String.valueOf(c) : String.format("%%%02X", (int) c));
        }
        return out.toString();
    }

    /** A bug must give an answer and not a hanging client. Its message stays inside, in the log. */
    private Http.Reply answer(Http.Request request) {
        try {
            return handler.apply(request);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.ERROR, "a bug: " + request.method() + " " + request.path(), e);
            return Http.Reply.json(500, Json.map("reason", "internal", "error", "internal error"));
        }
    }

    /** Closes the port at once. Requests that are being answered lose their connection. */
    @Override
    public void close() {
        server.stop(0);
        workers.shutdownNow();
    }
}
