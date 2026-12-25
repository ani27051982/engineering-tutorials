package com.tutorials.controlplane.http;

import com.tutorials.controlplane.support.Json;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * Requests and answers without the server around them, so that every part of the system can be
 * tested and simulated without a port.
 *
 * @author Animesh Kumar Dubey
 */
public final class Http {

    private Http() {
    }

    /**
     * A request.
     *
     * @param method  such as GET
     * @param path    the path, decoded, without the query
     * @param query   the text after the question mark, or an empty text
     * @param headers gives the first value of a header, or null
     * @param body    the body; one byte more than allowed if it was too long
     */
    public record Request(String method, String path, String query, UnaryOperator<String> headers, byte[] body) {

        /**
         * A header.
         *
         * @param name its name
         * @return its first value, or null
         */
        public String header(String name) {
            return headers.apply(name);
        }

        /** @return what follows {@code Authorization: Bearer}, or null */
        public String bearer() {
            String value = header("Authorization");
            return value != null && value.startsWith("Bearer ") ? value.substring(7) : null;
        }
    }

    /**
     * An answer.
     *
     * @param status  status code
     * @param type    content type
     * @param body    the body
     * @param headers more headers
     */
    public record Reply(int status, String type, byte[] body, Map<String, String> headers) {

        /**
         * An answer in plain text.
         *
         * @param status status code
         * @param text   the body
         * @return the answer
         */
        public static Reply text(int status, String text) {
            return new Reply(status, "text/plain; version=0.0.4; charset=utf-8", text.getBytes(StandardCharsets.UTF_8),
                    Map.of());
        }

        /**
         * An answer in JSON.
         *
         * @param status status code
         * @param body   maps, lists and simple values
         * @return the answer
         */
        public static Reply json(int status, Object body) {
            return new Reply(status, "application/json", Json.write(body).getBytes(StandardCharsets.UTF_8), Map.of());
        }

        /** @return the body as text */
        public String text() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    /**
     * A client for calls inside the system, without a proxy.
     *
     * @param connectMs how long to wait for a connection
     * @return the client
     */
    public static HttpClient client(long connectMs) {
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofMillis(connectMs)).build();
    }

    /**
     * Sends a request and waits for the answer.
     *
     * @param client  the client
     * @param request the request
     * @return the answer
     * @throws IOException if there is none, or if this thread was told to stop
     */
    public static HttpResponse<byte[]> send(HttpClient client, HttpRequest request) throws IOException {
        try {
            return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }
}
