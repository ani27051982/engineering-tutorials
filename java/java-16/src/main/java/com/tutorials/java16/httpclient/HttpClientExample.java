package com.tutorials.java16.httpclient;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;

/**
 * HttpClient additions in Java 16 (STANDARD API):
 * <ul>
 *   <li>{@link HttpRequest#newBuilder(HttpRequest, BiPredicate)}: a builder pre-filled from an
 *       existing request (URI, method, body publisher, headers, timeout, version, expect-continue),
 *       with a filter that decides which headers to copy. Useful for retries, redirects to another
 *       host (drop the Authorization header!) or adding a header to a request you did not build.</li>
 *   <li>{@link HttpRequest.BodyPublishers#concat(HttpRequest.BodyPublisher...)}: one request body
 *       made of several publishers, sent one after the other (e.g. a fixed preamble + a file).</li>
 * </ul>
 * The integration tests send these requests to a local {@code com.sun.net.httpserver.HttpServer}.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpClientExample {

    /** Longest wait for the response headers of one request. */
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private HttpClientExample() {
    }

    /**
     * Builds an authenticated POST request.
     *
     * @param uri  target
     * @param body text body
     * @return the request
     */
    public static HttpRequest original(URI uri, String body) {
        return HttpRequest.newBuilder(uri)
                .header("Authorization", "Bearer secret-token")
                .header("X-Trace", "abc-123")
                .header("Content-Type", "text/plain")
                // Without a timeout send() waits for ever when the server never answers.
                .timeout(TIMEOUT)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
    }

    /**
     * Copies a request for another host, keeping every header except Authorization.
     *
     * @param request the original request
     * @param newUri  where the copy should go
     * @return the copy
     */
    public static HttpRequest copyWithoutCredentials(HttpRequest request, URI newUri) {
        // The filter sees each (name, value) pair; return true to keep it.
        BiPredicate<String, String> keep = (name, value) -> !name.equalsIgnoreCase("Authorization");
        return HttpRequest.newBuilder(request, keep).uri(newUri).build();
    }

    /**
     * Builds a body from three parts with {@code BodyPublishers.concat}.
     *
     * @param parts text parts
     * @return a publisher whose content is all parts in order
     */
    public static HttpRequest.BodyPublisher concatenated(String... parts) {
        HttpRequest.BodyPublisher[] publishers = new HttpRequest.BodyPublisher[parts.length];
        for (int i = 0; i < parts.length; i++) {
            publishers[i] = HttpRequest.BodyPublishers.ofString(parts[i]);
        }
        // contentLength() of the result is the sum of the parts' lengths (or -1 if any is unknown).
        return HttpRequest.BodyPublishers.concat(publishers);
    }

    /**
     * Sends a POST and returns the response body.
     *
     * @param client the client
     * @param uri    target
     * @param body   body publisher
     * @return the response body
     * @throws IOException          on network errors
     * @throws InterruptedException if interrupted while waiting
     */
    public static String post(HttpClient client, URI uri, HttpRequest.BodyPublisher body)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(TIMEOUT).POST(body).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString()).body();
    }

    /**
     * Reads everything a body publisher would send, without any network (a publisher is a
     * {@code Flow.Publisher<ByteBuffer>}, so we can subscribe ourselves).
     *
     * @param publisher a body publisher
     * @return its content decoded as UTF-8
     * @throws IllegalStateException if the publisher fails or the calling thread is interrupted
     */
    public static String drain(HttpRequest.BodyPublisher publisher) {
        List<ByteBuffer> buffers = new ArrayList<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        publisher.subscribe(new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer item) {
                buffers.add(item);
            }

            @Override
            public void onError(Throwable throwable) {
                failure.set(throwable);
                done.countDown();
            }

            @Override
            public void onComplete() {
                done.countDown();
            }
        });
        try {
            done.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while reading the body", e);
        }
        if (failure.get() != null) {
            // What arrived before the error is only part of the body: never pass it off as the whole.
            throw new IllegalStateException("the body publisher failed", failure.get());
        }
        // Join the bytes first and decode once: a multi-byte character may be split between buffers.
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (ByteBuffer b : buffers) {
            byte[] chunk = new byte[b.remaining()];
            b.get(chunk);
            bytes.write(chunk, 0, chunk.length);
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }

    /**
     * The headers of a request in sorted order, for printing.
     *
     * @param request a request
     * @return header name to values
     */
    public static Map<String, List<String>> sortedHeaders(HttpRequest request) {
        return new TreeMap<>(request.headers().map());
    }

    /**
     * Prints a deterministic walkthrough (no network needed: only requests are built).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== HttpClient additions (Java 16) ==");
        HttpRequest request = original(URI.create("https://api.example.com/orders"), "order=1");
        out.println("original headers : " + sortedHeaders(request));
        HttpRequest copy = copyWithoutCredentials(request, URI.create("https://mirror.example.org/orders"));
        out.println("copy URI         : " + copy.uri());
        out.println("copy method      : " + copy.method());
        out.println("copy headers     : " + sortedHeaders(copy));
        out.println("copy keeps body  : " + copy.bodyPublisher().isPresent()
                + " (" + copy.bodyPublisher().get().contentLength() + " bytes)");
        HttpRequest.BodyPublisher body = concatenated("--start--\n", "payload\n", "--end--");
        out.println("concat length    : " + body.contentLength());
        out.println("concat content   : " + drain(body).replace("\n", "\\n"));
    }

    /**
     * Runs the demo on the console.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
