package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.nio.file.Paths;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Jvm;

/**
 * Integration: JEP 418 end to end. A fresh JVM with {@code samples/inet-resolver} on its class
 * path finds the provider through {@code META-INF/services}; from then on
 * {@code InetAddress} and even {@code HttpClient} (JEP 408 server on the other side) resolve
 * the tutorial names without DNS.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ResolverSpiIntegrationTest {

    private static String classPath(String... entries) {
        return String.join(File.pathSeparator, entries);
    }

    private static final String MAIN = Jvm.mainClasses().toString();
    private static final String TEST = Paths.get("target", "test-classes").toAbsolutePath().toString();
    private static final String SERVICES = Paths.get("samples", "inet-resolver").toAbsolutePath().toString();

    @Test
    void registeredProviderAnswersInetAddressLookups() {
        Jvm.Result result = Jvm.run("-cp", classPath(MAIN, SERVICES),
                "com.tutorials.java18.inetaddressresolver.SystemLookupMain");
        assertEquals(0, result.exitCode, result.toString());
        assertEquals(String.join("\n",
                "app.tutorial.test -> 10.0.0.7",
                "db.tutorial.test -> 10.0.0.8",
                "10.0.0.7 -> app.tutorial.test",
                "missing.tutorial.test -> UnknownHostException",
                ""), result.stdout);
    }

    @Test
    void httpClientConnectsThroughTheCustomResolver() {
        Jvm.Result result = Jvm.run("-cp", classPath(MAIN, TEST, SERVICES), "support.ResolverHttpProbe");
        assertEquals(0, result.exitCode, result.toString());
        assertEquals("200 served by SimpleFileServer", result.stdout.trim());
    }
}
