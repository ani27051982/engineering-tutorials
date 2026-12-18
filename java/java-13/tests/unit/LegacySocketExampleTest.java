package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java13.socket.LegacySocketExample;
import java.io.IOException;
import java.net.ServerSocket;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link LegacySocketExample}: echo, timeout and connection errors.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LegacySocketExampleTest {

    /** Lines are echoed upper-cased in order. */
    @Test
    void echo() throws Exception {
        try (ServerSocket server = LegacySocketExample.startEchoServer(1)) {
            assertEquals(List.of("A", "B C", ""), LegacySocketExample.exchange(server.getLocalPort(), List.of("a", "b c", "")));
        }
    }

    /** Two clients one after the other. */
    @Test
    void twoClients() throws Exception {
        try (ServerSocket server = LegacySocketExample.startEchoServer(2)) {
            assertEquals(List.of("ONE"), LegacySocketExample.exchange(server.getLocalPort(), List.of("one")));
            assertEquals(List.of("TWO"), LegacySocketExample.exchange(server.getLocalPort(), List.of("two")));
        }
    }

    /** A silent server triggers SocketTimeoutException. */
    @Test
    void timeout() {
        assertEquals("SocketTimeoutException", LegacySocketExample.readWithTimeout(100));
    }

    /** Connecting to a closed port fails with an IOException (ConnectException). */
    @Test
    void connectionRefused() throws Exception {
        int port;
        try (ServerSocket closed = new ServerSocket(0)) {
            port = closed.getLocalPort();
        }
        assertThrows(IOException.class, () -> LegacySocketExample.exchange(port, List.of("x")));
    }

    /** Closing the server while it waits for the next client ends its thread quietly. */
    @Test
    void closingTheServerStopsItsThread() throws Exception {
        Set<Thread> before = echoThreads();
        int port;
        Set<Thread> started;
        try (ServerSocket server = LegacySocketExample.startEchoServer(2)) {
            port = server.getLocalPort();
            started = echoThreads();
            started.removeAll(before);
            assertEquals(1, started.size());
            assertEquals(List.of("PING"), LegacySocketExample.exchange(port, List.of("ping")));
        }
        for (Thread t : started) {
            t.join(5_000);
            assertFalse(t.isAlive(), "echo-server thread still running");
        }
        assertThrows(IOException.class, () -> LegacySocketExample.exchange(port, List.of("again")));
    }

    private static Set<Thread> echoThreads() {
        Set<Thread> threads = new HashSet<>();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.getName().equals("echo-server")) {
                threads.add(t);
            }
        }
        return threads;
    }
}
