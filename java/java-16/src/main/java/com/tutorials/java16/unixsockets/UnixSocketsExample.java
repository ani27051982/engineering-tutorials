package com.tutorials.java16.unixsockets;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import jdk.net.ExtendedSocketOptions;
import jdk.net.UnixDomainPrincipal;

/**
 * Unix-domain socket channels (JEP 380, STANDARD in Java 16).
 *
 * <p>Unix-domain sockets connect processes on the SAME machine through a path in the file system
 * instead of an IP address and port. They are faster than loopback TCP (no TCP/IP stack), cannot
 * be reached from the network at all, and access is controlled with ordinary file permissions.
 * Docker's API socket and many databases use them. Java 16 supports them in the NIO channel API:
 * <ul>
 *   <li>{@link UnixDomainSocketAddress#of(Path)} as the address;</li>
 *   <li>{@code ServerSocketChannel.open(StandardProtocolFamily.UNIX)} and
 *       {@code SocketChannel.open(StandardProtocolFamily.UNIX)} (or {@code SocketChannel.open(address)});</li>
 *   <li>{@link ExtendedSocketOptions#SO_PEERCRED} (Linux/macOS) to ask WHO is on the other end.</li>
 * </ul>
 * Supported on Linux, macOS and Windows 10 (build 1803+) / Server 2019+. The old
 * {@code java.net.Socket} API does not support them; use channels.
 *
 * <p>Remember to delete the socket file: closing the server channel does not remove it, and binding
 * to an existing path fails with "Address already in use".
 *
 * @author Animesh Kumar Dubey
 */
public final class UnixSocketsExample {

    private UnixSocketsExample() {
    }

    /**
     * Tells whether this OS/JDK combination supports Unix-domain sockets.
     *
     * @return true if a UNIX-family channel can be opened
     */
    @SuppressWarnings("try") // the channel is opened only to see whether that is possible
    public static boolean supported() {
        try (ServerSocketChannel ignored = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            return true;
        } catch (UnsupportedOperationException | IOException e) {
            return false;
        }
    }

    /**
     * Starts a one-shot server on {@code socketFile}, connects a client, sends {@code request} and
     * returns the server's reply (the request upper-cased). Runs both ends in this thread, which
     * works because the request is tiny and fits in the socket buffers.
     *
     * @param socketFile path of the socket file to create (must not exist yet)
     * @param request    text to send
     * @return the reply
     */
    public static String echoUpperCase(Path socketFile, String request) {
        UnixDomainSocketAddress address = UnixDomainSocketAddress.of(socketFile);
        boolean bound = false;
        try (ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(address); // creates the socket file
            bound = true;
            try (SocketChannel client = SocketChannel.open(address);
                 SocketChannel accepted = server.accept()) {
                client.write(ByteBuffer.wrap(request.getBytes(StandardCharsets.UTF_8)));
                client.shutdownOutput(); // tell the server "that was everything"

                String received = readAll(accepted);
                accepted.write(ByteBuffer.wrap(received.toUpperCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)));
                accepted.shutdownOutput();
                return readAll(client);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            // The file outlives the channel, so remove it, but only if this call created it: when bind
            // fails because the path is taken, the file there belongs to somebody else.
            if (bound) {
                deleteQuietly(socketFile);
            }
        }
    }

    /**
     * Connects to a fresh server and reads the peer credentials of the accepted connection.
     *
     * @param socketFile path of the socket file to create
     * @return the user name of the connecting process (our own process here)
     */
    @SuppressWarnings("try") // the client only needs to be connected, it is not used otherwise
    public static String peerUser(Path socketFile) {
        UnixDomainSocketAddress address = UnixDomainSocketAddress.of(socketFile);
        boolean bound = false;
        try (ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(address);
            bound = true;
            try (SocketChannel client = SocketChannel.open(address);
                 SocketChannel accepted = server.accept()) {
                // SO_PEERCRED: the kernel reports the uid/gid of the process on the other end.
                UnixDomainPrincipal peer = accepted.getOption(ExtendedSocketOptions.SO_PEERCRED);
                return peer.user().getName();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            if (bound) {
                deleteQuietly(socketFile);
            }
        }
    }

    /** Reads until end-of-stream. */
    private static String readAll(SocketChannel channel) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(4096);
        while (channel.read(buffer) >= 0) {
            if (!buffer.hasRemaining()) {
                throw new IOException("message too large for this example");
            }
        }
        buffer.flip();
        return StandardCharsets.UTF_8.decode(buffer).toString();
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // best effort clean-up
        }
    }

    /**
     * Prints a deterministic walkthrough (paths are temporary and not printed).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Unix-domain socket channels (JEP 380, Java 16) ==");
        if (!supported()) {
            out.println("Unix-domain sockets are not supported on this platform");
            return;
        }
        try {
            Path dir = Files.createTempDirectory("uds");
            Path socket = dir.resolve("demo.sock");
            out.println("address type        = " + UnixDomainSocketAddress.of(socket).getClass().getSimpleName());
            out.println("echoUpperCase(hi)   = " + echoUpperCase(socket, "hello over a unix socket"));
            out.println("socket file removed = " + Files.notExists(socket));
            Files.deleteIfExists(dir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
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
