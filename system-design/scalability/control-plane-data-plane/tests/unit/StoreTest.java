package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.controlplane.http.Door;
import com.tutorials.controlplane.http.Http;
import com.tutorials.controlplane.store.DirectoryObjectStore;
import com.tutorials.controlplane.store.HttpObjectStore;
import com.tutorials.controlplane.store.MemoryObjectStore;
import com.tutorials.controlplane.store.ObjectStore;
import com.tutorials.controlplane.store.ObjectStoreServer;
import com.tutorials.controlplane.store.StoreException;
import com.tutorials.controlplane.store.StoreRights;
import com.tutorials.controlplane.support.CrashPlan;
import com.tutorials.controlplane.support.SimulatedCrash;
import com.tutorials.controlplane.support.VirtualClock;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The three object stores must do the same: in memory, in a folder, and over HTTP.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StoreTest {

    @TempDir
    private Path dir;

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static HttpObjectStore client(Door door, String password) {
        return new HttpObjectStore(door::address, password, 30_000);
    }

    private static void behaves(ObjectStore store) throws StoreException {
        assertEquals(Optional.empty(), store.get("a"));
        store.put("a", bytes("one"));
        assertArrayEquals(bytes("one"), store.get("a").orElseThrow().bytes());
        String tag = store.get("a").orElseThrow().tag();

        assertFalse(store.putIf("a", bytes("x"), null), "it is there already");
        assertFalse(store.putIf("a", bytes("x"), "another tag"));
        assertTrue(store.putIf("a", bytes("two"), tag));
        assertFalse(store.putIf("a", bytes("three"), tag), "the tag is from before");
        assertArrayEquals(bytes("two"), store.get("a").orElseThrow().bytes());
        assertFalse(store.putIf("b", bytes("x"), tag), "nothing to replace");
        assertTrue(store.putIf("b", bytes("x"), null));

        store.put("ab-1", new byte[0]);
        assertEquals(0, store.get("ab-1").orElseThrow().bytes().length);
        assertEquals(List.of("a", "ab-1"), store.list("a"));
        assertEquals(List.of(), store.list("c"));
        store.delete("a");
        store.delete("a");
        assertEquals(List.of("ab-1", "b"), store.list(""));
    }

    @Test
    void inMemory() throws StoreException {
        MemoryObjectStore store = new MemoryObjectStore();
        behaves(store);
        assertEquals(18, store.calls());
        assertEquals(9, store.bytesRead());
    }

    @Test
    void inAFolder() throws IOException {
        behaves(new DirectoryObjectStore(dir.resolve("x/y")));
    }

    @Test
    void overHttp() throws IOException {
        try (Door door = ObjectStoreServer.open(new DirectoryObjectStore(dir), new StoreRights().allow("secret", "*"),
                1_000)) {
            HttpObjectStore store = client(door, "secret");
            behaves(store);
            assertEquals(18, store.calls());
        }
    }

    @Test
    void namesDoNotLeadOutOfTheFolder() throws IOException {
        DirectoryObjectStore store = new DirectoryObjectStore(dir.resolve("store"));
        Files.writeString(dir.resolve("private"), "x");
        for (String name : List.of("../private", "", "A", "a/b", "a.new", "-a", "x".repeat(90))) {
            assertThrows(StoreException.class, () -> store.get(name), name);
            assertThrows(StoreException.class, () -> store.put(name, new byte[1]), name);
        }
    }

    @Test
    void aBrokenFolderIsAStoreThatDoesNotWork() throws IOException {
        DirectoryObjectStore store = new DirectoryObjectStore(dir.resolve("store"));
        Files.delete(dir.resolve("store"));
        assertThrows(StoreException.class, () -> store.list(""));
        try (Door door = ObjectStoreServer.open(store, new StoreRights().allow("secret", "*"),
                1_000)) {
            assertEquals("the object store says 500", assertThrows(StoreException.class,
                    () -> client(door, "secret").put("a", new byte[1])).getMessage());
        }
    }

    @Test
    void everybodyMayWriteOnlyWhatIsTheirs() throws IOException {
        StoreRights rights = new StoreRights().allow("publisher", "*").allow("gateway-1", "report-gateway-1");
        assertEquals(401, rights.status(null, false, "a"));
        assertEquals(401, rights.status("guess", false, "a"));
        assertEquals(200, rights.status("gateway-1", false, "settings-1"));
        assertEquals(200, rights.status("gateway-1", true, "report-gateway-1"));
        assertEquals(403, rights.status("gateway-1", true, "report-gateway-10"), "that is somebody else");
        assertEquals(403, rights.status("gateway-1", true, "pointer-rest"));
        assertEquals(200, rights.status("publisher", true, "pointer-rest"));
        assertEquals(200, new StoreRights().allow("p", "settings-*").status("p", true, "settings-1"));
        assertEquals(403, new StoreRights().allow("p", "settings-*").status("p", true, "stop-list"));
        try (Door door = ObjectStoreServer.open(new DirectoryObjectStore(dir), rights, 1_000)) {
            assertThrows(StoreException.class, () -> client(door, "gateway-1").put("pointer-rest", new byte[1]));
            assertThrows(StoreException.class, () -> client(door, "gateway-1").delete("pointer-rest"));
            assertThrows(StoreException.class, () -> client(door, "guess").list(""));
            client(door, "gateway-1").put("report-gateway-1", new byte[1_000]);
            assertEquals("the object store says 413", assertThrows(StoreException.class, () -> client(door,
                    "publisher").put("settings-1", new byte[1_001])).getMessage());
            for (String[] call : new String[][] {{"GET", "/nothing", "404"}, {"GET", "/other/a", "404"},
                {"PATCH", "/objects/a", "405"}}) {
                HttpRequest request = HttpRequest.newBuilder(URI.create("http://" + door.address() + call[1]))
                        .header("Authorization", "Bearer publisher")
                        .method(call[0], HttpRequest.BodyPublishers.noBody()).build();
                assertEquals(Integer.parseInt(call[2]), Http.send(Http.client(30_000), request).statusCode(), call[1]);
            }
        }
    }

    @Test
    void aWriterThatDiesInTheMiddleLeavesNothing() throws IOException {
        try (Door door = ObjectStoreServer.open(new DirectoryObjectStore(dir), new StoreRights().allow("p", "*"),
                1_000);
             Socket socket = new Socket("127.0.0.1", Integer.parseInt(door.address().split(":")[1]))) {
            OutputStream out = socket.getOutputStream();
            out.write(bytes("PUT /objects/a HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer p\r\n"
                    + "Content-Length: 100\r\n\r\nhalf"));
            socket.shutdownOutput();
            // Whatever the server says to a caller that is gone, it has finished with the request after that.
            socket.getInputStream().readAllBytes();
            assertEquals(List.of(), client(door, "p").list(""));
        }
    }

    @Test
    void theStoreInMemoryCanFail() throws StoreException {
        VirtualClock clock = new VirtualClock(0);
        MemoryObjectStore store = new MemoryObjectStore(clock, 40, 1_000);
        store.put("a", bytes("one"));
        assertEquals(40, clock.nowMs());
        store.setDown(true);
        assertThrows(StoreException.class, () -> store.get("a"));
        assertEquals(1_040, clock.nowMs());
        store.setDown(false);
        store.damageReads(b -> bytes("bad"));
        assertArrayEquals(bytes("bad"), store.get("a").orElseThrow().bytes());
        store.damageReads(b -> b);
        store.setHook(new CrashPlan(1));
        assertThrows(SimulatedCrash.class, () -> store.put("a", bytes("2222")));
        assertArrayEquals(bytes("22"), store.get("a").orElseThrow().bytes(), "half of it is there");
    }

    @Test
    void aStoreThatIsNotThereAnswersWithAnException() throws IOException {
        Door door = new Door(0, 10, r -> Http.Reply.text(200, ""));
        String address = door.address();
        door.close();
        HttpObjectStore store = new HttpObjectStore(() -> address, "x", 30_000);
        assertThrows(StoreException.class, () -> store.get("a"));
        assertThrows(StoreException.class, () -> store.list(""));
    }

    /** Sends a target as it is, which the client of the JDK does not do. */
    private static String raw(Door door, String target, Charset charset) throws IOException {
        String[] at = door.address().split(":");
        try (Socket s = new Socket(at[0], Integer.parseInt(at[1]))) {
            s.getOutputStream().write(("GET " + target + " HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
                    .getBytes(charset));
            return new String(s.getInputStream().readAllBytes(), StandardCharsets.US_ASCII).split("\r\n\r\n")[1];
        }
    }

    @Test
    void aDoorAnswersEvenIfTheHandlerFails() throws IOException {
        Function<Http.Request, Http.Reply> handler = r -> {
            if (r.path().equals("/bug")) {
                throw new IllegalStateException("a secret detail");
            }
            return Http.Reply.text(200, r.query() + "," + r.body().length + "," + r.bearer());
        };
        try (Door door = new Door(0, 10, handler)) {
            HttpRequest bug = HttpRequest.newBuilder(URI.create("http://" + door.address() + "/bug")).build();
            assertEquals("{\"reason\":\"internal\",\"error\":\"internal error\"}",
                    new String(Http.send(Http.client(30_000), bug).body(), StandardCharsets.UTF_8));
            HttpRequest large = HttpRequest.newBuilder(URI.create("http://" + door.address() + "/?a=b"))
                    .header("Authorization", "Basic x").POST(HttpRequest.BodyPublishers.ofString("x".repeat(50)))
                    .build();
            assertEquals("a=b,11,null", new String(Http.send(Http.client(30_000), large).body(),
                    StandardCharsets.UTF_8));
            assertEquals("a=%C3%A9,0,null", raw(door, "/?a=\u00e9", StandardCharsets.UTF_8));
            assertEquals("a=%E9,0,null", raw(door, "/?a=\u00e9", StandardCharsets.ISO_8859_1));
            Thread.currentThread().interrupt();
            assertThrows(IOException.class, () -> Http.send(Http.client(30_000), large));
            assertTrue(Thread.interrupted());
        }
    }
}
