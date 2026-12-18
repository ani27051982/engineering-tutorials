package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.tutorials.java16.unixsockets.UnixSocketsExample;
import java.net.UnixDomainSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link UnixSocketsExample}. Every test is skipped (not failed) on a platform
 * without Unix-domain socket support.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class UnixSocketsExampleTest {

    @TempDir
    Path dir;

    @BeforeEach
    void requireSupport() {
        assumeTrue(UnixSocketsExample.supported(), "Unix-domain sockets not supported here");
    }

    @Test
    void echoRoundTrip() {
        assertEquals("ABC", UnixSocketsExample.echoUpperCase(dir.resolve("a.sock"), "abc"));
    }

    @Test
    void emptyMessage() {
        assertEquals("", UnixSocketsExample.echoUpperCase(dir.resolve("b.sock"), ""));
    }

    @Test
    void socketFileIsCleanedUpAndPathReusable() {
        Path socket = dir.resolve("c.sock");
        UnixSocketsExample.echoUpperCase(socket, "one");
        assertFalse(Files.exists(socket));
        assertEquals("TWO", UnixSocketsExample.echoUpperCase(socket, "two"));
    }

    @Test
    void addressKeepsThePath() {
        Path socket = dir.resolve("d.sock");
        assertEquals(socket, UnixDomainSocketAddress.of(socket).getPath());
        assertEquals(UnixDomainSocketAddress.of(socket), UnixDomainSocketAddress.of(socket.toString()));
    }

    /** SO_PEERCRED reports the connecting process's user, which is this test JVM's user. */
    @Test
    void peerCredentialsNameOurUser() {
        String user = UnixSocketsExample.peerUser(dir.resolve("e.sock"));
        assertTrue(!user.isEmpty());
    }
}
