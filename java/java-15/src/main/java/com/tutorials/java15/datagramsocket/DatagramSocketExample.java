package com.tutorials.java15.datagramsocket;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/**
 * Reimplementation of the legacy DatagramSocket API (JEP 373, Java 15, JVM / implementation change).
 *
 * <p>{@link DatagramSocket} and {@code MulticastSocket} date from Java 1.0 and were implemented on
 * top of old, hard-to-maintain native code. Java 15 rebuilt them on top of the NIO
 * {@code DatagramChannel} implementation (the same move Java 13 made for {@code Socket} in JEP 353).
 * The public API did not change: existing code keeps working, which is exactly what this lesson
 * shows with a loopback echo. The motivation was maintainability and readiness for virtual
 * threads (Project Loom), whose blocking operations need NIO-based sockets.
 *
 * <p>If an application is hit by a behaviour difference, Java 15 still allowed switching back
 * with {@code -Djdk.net.usePlainDatagramSocketImpl=true}; that fallback was removed in Java 18.
 *
 * @author Animesh Kumar Dubey
 */
public final class DatagramSocketExample {

    private DatagramSocketExample() {
    }

    /**
     * Sends one datagram to a socket on the loopback interface and returns what arrived.
     *
     * @param message the text to send
     * @return the text the receiving socket read
     */
    public static String roundTrip(String message) {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        // Port 0 = let the OS pick a free port, so tests never collide with each other.
        try (DatagramSocket receiver = new DatagramSocket(new InetSocketAddress(loopback, 0));
             DatagramSocket sender = new DatagramSocket(new InetSocketAddress(loopback, 0))) {
            // Never block forever in a test: give up after 5 seconds.
            receiver.setSoTimeout(5_000);
            byte[] payload = message.getBytes(StandardCharsets.UTF_8);
            sender.send(new DatagramPacket(payload, payload.length, receiver.getLocalSocketAddress()));

            byte[] buffer = new byte[1024];
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            receiver.receive(packet);
            // Only the first getLength() bytes of the buffer belong to this datagram.
            return new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Shows that a datagram larger than the receive buffer is silently truncated (UDP semantics,
     * unchanged by the reimplementation).
     *
     * @param message   the text to send
     * @param bufferSize size of the receive buffer
     * @return the (possibly truncated) text that was received
     */
    public static String roundTripWithBuffer(String message, int bufferSize) {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        try (DatagramSocket receiver = new DatagramSocket(new InetSocketAddress(loopback, 0));
             DatagramSocket sender = new DatagramSocket(new InetSocketAddress(loopback, 0))) {
            receiver.setSoTimeout(5_000);
            byte[] payload = message.getBytes(StandardCharsets.UTF_8);
            // connect() fixes the peer, so send() needs no address on the packet
            sender.connect(receiver.getLocalSocketAddress());
            sender.send(new DatagramPacket(payload, payload.length));
            DatagramPacket packet = new DatagramPacket(new byte[bufferSize], bufferSize);
            receiver.receive(packet);
            return new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Prints a deterministic walkthrough (ports are random, so they are not printed).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== DatagramSocket reimplemented on NIO (JEP 373, Java 15) ==");
        out.println("roundTrip(\"ping\")                 = " + roundTrip("ping"));
        out.println("roundTrip(\"grüße\") (UTF-8 bytes)  = " + roundTrip("grüße"));
        out.println("roundTripWithBuffer(\"abcdef\", 3)  = " + roundTripWithBuffer("abcdef", 3) + "  (truncated)");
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
