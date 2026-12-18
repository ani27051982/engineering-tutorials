package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java13.socket.LegacySocketExample;
import java.io.IOException;
import java.net.ServerSocket;
import java.util.List;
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
}
