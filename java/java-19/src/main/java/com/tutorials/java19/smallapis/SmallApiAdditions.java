package com.tutorials.java19.smallapis;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Random;
import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;

/**
 * Smaller Java 19 API additions (Standard).
 *
 * <ul>
 *   <li>{@link Objects#toIdentityString(Object)}: what {@code Object.toString()} would return
 *       ({@code ClassName@hexIdentityHash}) even if the class overrides {@code toString}.
 *       Useful in logs and debuggers to tell two equal-looking objects apart.</li>
 *   <li>{@link Random#from(RandomGenerator)}: wraps any Java 17 {@link RandomGenerator}
 *       (e.g. an L64X128MixRandom) as a {@code java.util.Random}, for old APIs such as
 *       {@code Collections.shuffle(list, Random)} that only accept a {@code Random}.</li>
 *   <li>{@code HttpClient.Builder.localAddress(InetAddress)}: choose the local address the
 *       client's sockets bind to (multi-homed machines, tests on 127.0.0.x aliases).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class SmallApiAdditions {

    /** A record: its generated toString hides which instance it is. */
    public record Point(int x, int y) {
    }

    private SmallApiAdditions() {
    }

    /** The identity string, e.g. "com.example.Point@1b6d3586" (hash differs per run). */
    public static String identity(Object o) {
        return Objects.toIdentityString(o);
    }

    /** {@code n} ints from a seeded L64X128MixRandom, consumed through the legacy Random API. */
    public static int[] legacyInts(long seed, int n, int bound) {
        RandomGenerator modern = RandomGeneratorFactory.of("L64X128MixRandom").create(seed);
        Random legacy = Random.from(modern);
        int[] values = new int[n];
        for (int i = 0; i < n; i++) {
            values[i] = legacy.nextInt(bound);
        }
        return values;
    }

    /**
     * Starts a server that answers with the remote (client) address it sees, then calls it with
     * a client bound to {@code local}. Returns the address the server saw.
     */
    public static String remoteAddressSeenByServer(InetAddress local) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", exchange -> {
                byte[] body = exchange.getRemoteAddress().getAddress().getHostAddress().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            try {
                // Java 19: bind the client's sockets to a chosen local address.
                HttpClient client = HttpClient.newBuilder().localAddress(local).build();
                URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
                return client.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString()).body();
            } finally {
                server.stop(0);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Prints the walkthrough (identity hashes are never printed: they change between runs). */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 19, API] Objects.toIdentityString, Random.from, HttpClient.Builder.localAddress");
        Point a = new Point(1, 2);
        Point b = new Point(1, 2);
        out.println("a.toString() = " + a + ", b.toString() = " + b + ", equal = " + a.equals(b));
        out.println("identity strings differ = " + !identity(a).equals(identity(b)));
        out.println("identity string starts with = " + identity(a).substring(0, identity(a).indexOf('@') + 1));
        out.println("Random.from(L64X128MixRandom seed 42).nextInt(100) x5 = "
                + java.util.Arrays.toString(legacyInts(42, 5, 100)));
        out.println("server saw client from = " + remoteAddressSeenByServer(InetAddress.getLoopbackAddress()));
        try {
            // The wrapper cannot reseed the generator it wraps.
            Random.from(RandomGeneratorFactory.of("L64X128MixRandom").create(1)).setSeed(1);
        } catch (UnsupportedOperationException e) {
            out.println("Random.from(...).setSeed -> UnsupportedOperationException");
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
