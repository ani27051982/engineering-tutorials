package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java26.aotcache.AotCacheAnyGcExample;
import com.tutorials.java26.http3.Http3ClientExample;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpOption;
import java.net.http.HttpOption.Http3DiscoveryMode;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for the command builders of {@link AotCacheAnyGcExample} (JEP 516) and the request
 * builders of {@link Http3ClientExample} (JEP 517). The real child JVMs and HTTP exchanges are in
 * the integration suite.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ToolingAndHttpUnitTest {

    /** AOT command lines. */
    @Nested
    class AotCache {

        @Test
        void trainingPutsGcOptionsFirst() {
            assertEquals(List.of("-XX:+UseZGC", "-XX:AOTCacheOutput=c.aot", "-cp", "a.jar", "Main"),
                    AotCacheAnyGcExample.train(List.of("-XX:+UseZGC"), Path.of("a.jar"), Path.of("c.aot"), "Main"));
        }

        @Test
        void productionRunInsistsOnTheCache() {
            List<String> args = AotCacheAnyGcExample.run(List.of(), Path.of("a.jar"), Path.of("c.aot"), "Main");
            assertTrue(args.contains("-XX:AOTMode=on"));
            assertTrue(args.contains("-XX:AOTCache=c.aot"));
        }

        @Test
        void streamableFormatIsADiagnosticSwitch() {
            assertEquals(List.of("-XX:+UnlockDiagnosticVMOptions", "-XX:+AOTStreamableObjects"),
                    AotCacheAnyGcExample.forceStreamable());
        }

        @Test
        void writeJarPacksTheGivenClasses(@TempDir Path dir) throws Exception {
            Path classes = Path.of("target/classes");
            String entry = AotCacheAnyGcExample.TrainingApp.class.getName().replace('.', '/') + ".class";
            Path jar = AotCacheAnyGcExample.writeJar(classes, dir.resolve("app.jar"), List.of(entry));
            assertTrue(Files.size(jar) > 0);
            try (JarFile file = new JarFile(jar.toFile())) {
                assertTrue(file.getJarEntry(entry) != null);
                assertTrue(file.getManifest() != null);
            }
        }
    }

    /** HTTP/3 request configuration. */
    @Nested
    class Http3 {

        @Test
        void clientPrefersHttp3() {
            try (HttpClient client = Http3ClientExample.http3Client()) {
                assertEquals(HttpClient.Version.HTTP_3, client.version());
            }
        }

        @Test
        void requestCarriesVersionAndDiscoveryMode() {
            HttpRequest request = Http3ClientExample.http3Request(URI.create("https://example.invalid/"));
            assertEquals(HttpClient.Version.HTTP_3, request.version().orElseThrow());
            assertEquals(Http3DiscoveryMode.ALT_SVC, request.getOption(HttpOption.H3_DISCOVERY).orElseThrow());
        }

        @Test
        void optionsAreAbsentUnlessSet() {
            HttpRequest plain = HttpRequest.newBuilder(URI.create("https://example.invalid/")).build();
            assertTrue(plain.getOption(HttpOption.H3_DISCOVERY).isEmpty());
            assertTrue(plain.version().isEmpty());
        }

        @Test
        void threeDiscoveryModes() {
            assertEquals(java.util.Set.of(Http3DiscoveryMode.ANY, Http3DiscoveryMode.ALT_SVC, Http3DiscoveryMode.HTTP_3_URI_ONLY),
                    java.util.Set.of(Http3DiscoveryMode.values()));
            assertEquals(Http3DiscoveryMode.class, HttpOption.H3_DISCOVERY.type());
        }

        @Test
        void http2RemainsTheDefault() {
            try (HttpClient client = HttpClient.newHttpClient()) {
                assertEquals(HttpClient.Version.HTTP_2, client.version());
            }
        }
    }
}
