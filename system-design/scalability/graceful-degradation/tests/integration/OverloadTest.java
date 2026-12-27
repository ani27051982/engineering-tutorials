package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.degradation.GracefulDegradationApplication;
import com.tutorials.degradation.core.Config;
import com.tutorials.degradation.http.Json;
import com.tutorials.degradation.model.Dependency;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * What the real server does when requests wait for a worker, when a client never finishes its
 * request, and when a handler breaks. Raw sockets, because an HTTP client cannot send half a request.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class OverloadTest {

    private static final String HALF_A_POST = "POST /checkout HTTP/1.1\r\nHost: x\r\nContent-Length: 2\r\n\r\n{";

    private static Socket open(GracefulDegradationApplication.Running app, String text) throws IOException {
        Socket s = new Socket("127.0.0.1", app.server().port());
        s.setSoTimeout(30_000);
        s.getOutputStream().write(text.getBytes(StandardCharsets.US_ASCII));
        s.getOutputStream().flush();
        return s;
    }

    private static String get(GracefulDegradationApplication.Running app, String path) throws IOException {
        try (Socket s = open(app, "GET " + path + " HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")) {
            return new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Map<String, Object> body(String response) {
        return Json.parseObject(response.substring(response.indexOf("\r\n\r\n") + 4));
    }

    @Test
    void theWaitForAWorkerCountsAgainstTheBudgetAndRaisesTheBrownoutLevel() throws Exception {
        Config cfg = GracefulDegradationApplication.demoConfig();
        cfg.httpWorkers = 1;
        List<String> logs = new CopyOnWriteArrayList<>();
        GracefulDegradationApplication.Running app = GracefulDegradationApplication.start(0, cfg, logs::add);
        try (Socket busy = open(app, HALF_A_POST); // occupies the only worker until its last byte
             Socket page = open(app, "GET /products/sku-1?region=eu HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")) {
            while (app.server().waiting() == 0) {
                Thread.onSpinWait();
            }
            long until = System.nanoTime() + cfg.budgetMicros * 1_000;
            while (System.nanoTime() < until) { // the page has been waiting for longer than its whole budget
                Thread.sleep(5);
            }
            busy.getOutputStream().write('}');
            String r = new String(page.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(r.startsWith("HTTP/1.1 503"), r);
            assertTrue(r.toLowerCase(java.util.Locale.ROOT).contains("retry-after: 1"), r);
            assertEquals("queue_timeout", body(r).get("failure"));
            assertTrue(((Number) body(r).get("latencyMs")).doubleValue() >= 60, r);
            // the controller closes its window within a second, and the line follows just after the change
            long limit = System.nanoTime() + 20_000_000_000L;
            while (logs.stream().noneMatch(l -> l.contains("brownout level changed")) && System.nanoTime() < limit) {
                Thread.sleep(20);
            }
            assertTrue(app.pages().controller("eu").maxLevel() >= 1, "the overload raised the level");
            assertTrue(logs.stream().anyMatch(l -> l.contains("brownout level changed")), "and it is in the log");
        } finally {
            app.stop();
        }
    }

    @Test
    void clientsThatNeverFinishTheirRequestAreCutOff() throws Exception {
        Config cfg = GracefulDegradationApplication.demoConfig();
        GracefulDegradationApplication.Running app = GracefulDegradationApplication.start(0, cfg, l -> { });
        List<Socket> stuck = new ArrayList<>();
        try {
            for (int i = 0; i < cfg.httpWorkers; i++) {
                stuck.add(open(app, HALF_A_POST));
            }
            String health = "";
            long limit = System.nanoTime() + 30_000_000_000L;
            while (health.isEmpty() && System.nanoTime() < limit) {
                try {
                    health = get(app, "/health");
                } catch (SocketException e) {
                    // it arrived with the stuck ones and waited as long as they did: ask again
                }
            }
            assertTrue(health.startsWith("HTTP/1.1 200"), "answered although no client let go: " + health);
            for (Socket s : stuck) {
                try (InputStream in = s.getInputStream()) {
                    assertEquals(-1, in.read(), "closed by the server");
                } catch (SocketTimeoutException e) {
                    throw new AssertionError("still open", e);
                } catch (SocketException e) {
                    // a reset is as good as an end of stream
                }
            }
        } finally {
            for (Socket s : stuck) {
                s.close();
            }
            app.stop();
        }
    }

    @Test
    void aPathOfThousandsOfSlashesDoesNotHoldAWorker() throws Exception {
        GracefulDegradationApplication.Running app = GracefulDegradationApplication.start(0,
                GracefulDegradationApplication.demoConfig(), l -> { });
        try {
            long start = System.nanoTime();
            for (int i = 0; i < 5; i++) {
                assertTrue(get(app, "/a" + "/".repeat(60_000) + "b").startsWith("HTTP/1.1 404"));
            }
            assertTrue(get(app, "/health///").startsWith("HTTP/1.1 200"), "slashes at the end are still ignored");
            // milliseconds, against ten seconds and more for each one when the time grew with the square
            assertTrue(System.nanoTime() - start < 10_000_000_000L);
        } finally {
            app.stop();
        }
    }

    @Test
    void aBrokenHandlerAnswers500InsteadOfClosingTheConnection() throws Exception {
        Config cfg = GracefulDegradationApplication.demoConfig();
        cfg.specs.remove(Dependency.ADS); // a defect: rendering a page now throws
        List<String> logs = new CopyOnWriteArrayList<>();
        GracefulDegradationApplication.Running app = GracefulDegradationApplication.start(0, cfg, logs::add);
        try {
            String r = get(app, "/products/sku-1");
            assertTrue(r.startsWith("HTTP/1.1 500"), "answer: " + r);
            assertEquals("internal error", body(r).get("error"));
            assertTrue(get(app, "/health").startsWith("HTTP/1.1 200"));
            for (int i = 0; i < 1_000 && logs.stream().noneMatch(l -> l.contains("no spec for ADS")); i++) {
                Thread.sleep(5);
            }
            assertTrue(logs.stream().anyMatch(l -> l.contains("\"level\":\"ERROR\"") && l.contains("no spec for ADS")));
        } finally {
            app.stop();
        }
    }
}
