package com.tutorials.controlplane.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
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
                    query == null ? "" : query, ex.getRequestHeaders()::getFirst,
                    ex.getRequestBody().readNBytes(maxBody + 1));
            Http.Reply reply = answer(request);
            ex.getResponseHeaders().set("Content-Type", reply.type());
            reply.headers().forEach(ex.getResponseHeaders()::set);
            // -1 means "no body" to this server, and 0 would mean "of unknown length".
            ex.sendResponseHeaders(reply.status(), reply.body().length == 0 ? -1 : reply.body().length);
            ex.getResponseBody().write(reply.body());
        }
    }

    /** A bug must give an answer and not a hanging client. Its message stays inside. */
    private Http.Reply answer(Http.Request request) {
        try {
            return handler.apply(request);
        } catch (RuntimeException e) {
            return Http.Reply.text(500, "internal error");
        }
    }

    /** Closes the port at once. Requests that are being answered lose their connection. */
    @Override
    public void close() {
        server.stop(0);
        workers.shutdownNow();
    }
}
