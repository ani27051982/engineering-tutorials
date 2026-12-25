package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.controlplane.ControlPlaneApplication;
import com.tutorials.controlplane.Platform;
import com.tutorials.controlplane.http.Door;
import com.tutorials.controlplane.http.Http;
import com.tutorials.controlplane.settings.SigningKey;
import com.tutorials.controlplane.sim.HttpLoadRun;
import com.tutorials.controlplane.sim.LoadTestMain;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The system as {@code make run} and {@code make load-test} start it, with all its loops running.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class RealRunTest {

    @TempDir
    private Path dir;
    private final HttpClient http = Http.client(TestPlatform.PATIENCE_MS);

    private String get(String url) throws IOException {
        return new String(Http.send(http, HttpRequest.newBuilder(URI.create(url)).build()).body(),
                StandardCharsets.UTF_8);
    }

    private static String env(Path dir, String name) throws IOException {
        return Files.readAllLines(dir.resolve("env")).stream().filter(l -> l.startsWith(name + "=")).findFirst()
                .orElseThrow().substring(name.length() + 1);
    }

    @Test
    void customersNoticeNothingWhilePartsDisappearAndAllServersRestart() throws Exception {
        Map<String, Object> result = HttpLoadRun.run(dir, 4, 150);
        assertEquals(List.of(), result.get("problems"));
        assertEquals(3L, result.get("settings_version_at_the_end"));
        assertTrue((Long) result.get("requests") >= 600);
    }

    @Test
    void theLoadTestRuns() throws Exception {
        LoadTestMain.main(new String[] {"20"});
    }

    @Test
    void partsCanBeSwitchedOffAndOnAgain() throws Exception {
        Files.createDirectories(dir.resolve("run/old"));
        Files.writeString(dir.resolve("run/old/file"), "from an earlier run");
        SigningKey key = SigningKey.generate();
        Map<String, String> env = Map.of("SETTINGS_SIGNING_KEY", key.toText());
        try (Platform p = ControlPlaneApplication.start(0, dir.resolve("run"), false, env);
             Door lab = ControlPlaneApplication.lab(p, dir.resolve("run"))) {
            assertTrue(Files.notExists(dir.resolve("run/old")));
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(
                    dir.resolve("run/env"))), "there are logins in it");
            String base = env(dir.resolve("run"), "LAB");
            assertEquals("http://" + lab.address(), base);
            for (String path : List.of("/control-plane/stop", "/store/stop", "/servers/restart", "/store/start",
                    "/control-plane/start")) {
                assertEquals("{\"done\":\"" + path + "\"}", get(base + path));
            }
            assertTrue(get(base + "/unknown").contains("nothing to break"));
            assertEquals("http://" + p.adminAddress(), env(dir.resolve("run"), "ADMIN"), "the new port");
            assertTrue(get("http://" + p.customerAddress() + "/health").contains("\"ok\""));
            // Something in the way: the new address cannot be written down.
            Files.delete(dir.resolve("run/env"));
            assertTrue(get(base + "/control-plane/start").contains("NoSuchFile"));
            p.database();
        }
    }

    @Test
    void mainStartsTheSystem() throws IOException {
        // It runs until this JVM ends, so its folder is not one that JUnit wants to delete.
        Path run = Path.of("target", "main-test");
        ControlPlaneApplication.main(new String[] {"0", run.toString(), "quiet"});
        assertTrue(get(env(run, "SHOP") + "/health").contains("\"ready\":true"));
    }
}
