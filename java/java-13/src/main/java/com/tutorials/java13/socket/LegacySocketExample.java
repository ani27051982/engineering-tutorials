package com.tutorials.java13.socket;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reimplementation of the legacy Socket API (JEP 353, Java 13), seen from user code.
 *
 * <p>{@link Socket} and {@link ServerSocket} date from Java 1.0. Their implementation
 * ({@code PlainSocketImpl}) was a mix of old Java and C code that was hard to maintain and did not
 * fit virtual threads (later Project Loom). Java 13 swaps in {@code NioSocketImpl}, written on top
 * of the NIO internals. <b>The public API does not change at all</b>: this example is ordinary
 * socket code, and that it keeps working is exactly the point. In Java 13 the old implementation
 * can still be selected with {@code -Djdk.net.usePlainSocketImpl=true} as a safety net (the
 * integration test runs a child JVM with it).
 *
 * <p>Behaviour notes from the JEP: timeouts and {@code close()} while another thread is blocked
 * now behave consistently, and socket I/O no longer uses a thread stack buffer for large reads.
 *
 * <p>Status: JVM / implementation change (JEP 353), no new API.
 *
 * @author Animesh Kumar Dubey
 */
public final class LegacySocketExample {

    private LegacySocketExample() {
    }

    /**
     * Starts an echo server on a free loopback port that answers each line upper-cased, for
     * {@code clients} connections, on a background thread.
     *
     * @return the bound server socket (close it to stop the server)
     */
    public static ServerSocket startEchoServer(int clients) {
        try {
            ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread thread = new Thread(() -> serve(server, clients), "echo-server");
            thread.setDaemon(true);
            thread.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Server loop: one client at a time, one upper-cased reply per line, until the client closes. */
    private static void serve(ServerSocket server, int clients) {
        for (int i = 0; i < clients; i++) {
            try (Socket client = server.accept();
                 BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                 PrintWriter out = new PrintWriter(client.getOutputStream(), true, StandardCharsets.UTF_8)) {
                String line;
                while ((line = in.readLine()) != null) {
                    out.println(line.toUpperCase(Locale.ROOT));
                }
            } catch (IOException e) {
                return; // server closed: stop quietly
            }
        }
    }

    /**
     * Connects, sends every message as a line and returns the replies in order.
     *
     * @throws IOException when the server cannot be reached or does not answer in time
     */
    public static List<String> exchange(int port, List<String> messages) throws IOException {
        List<String> replies = new ArrayList<>();
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port);
             BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8)) {
            socket.setSoTimeout(5_000); // read timeout: SocketTimeoutException instead of hanging
            for (String message : messages) {
                out.println(message);
                replies.add(in.readLine());
            }
        }
        return replies;
    }

    /**
     * Reads from a server that never answers, to show the read timeout.
     *
     * @return the simple name of the exception that ended the read
     */
    public static String readWithTimeout(int timeoutMillis) {
        try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
             Socket socket = new Socket(InetAddress.getLoopbackAddress(), silent.getLocalPort())) {
            socket.setSoTimeout(timeoutMillis);
            socket.getInputStream().read();
            return "no timeout?!";
        } catch (SocketTimeoutException e) {
            return e.getClass().getSimpleName();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Prints the walkthrough; deterministic (the port number is never printed). */
    public static void demo(PrintStream out) {
        out.println("[JVM / implementation in Java 13, JEP 353] same java.net.Socket API, new NioSocketImpl underneath");
        try (ServerSocket server = startEchoServer(1)) {
            out.println("echo replies: " + exchange(server.getLocalPort(), List.of("hello", "java 13")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        out.println("read from a silent server with soTimeout=200ms -> " + readWithTimeout(200));
        out.println("old implementation (Java 13 only): -Djdk.net.usePlainSocketImpl=true");
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
