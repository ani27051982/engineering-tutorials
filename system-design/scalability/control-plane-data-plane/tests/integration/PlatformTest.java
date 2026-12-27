package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.controlplane.control.Role;
import com.tutorials.controlplane.data.DataServer;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The whole system over HTTP: customers, operators, the stop list, and parts that fail.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class PlatformTest {

    @TempDir
    private Path dir;
    private TestPlatform t;
    private String editor;
    private String publisher;

    @BeforeEach
    void start() throws IOException {
        t = new TestPlatform(dir, 600_000);
        editor = t.platform.adminLogin("eddie", Role.EDITOR);
        publisher = t.platform.adminLogin("pat", Role.PUBLISHER);
    }

    @AfterEach
    void stop() {
        t.close();
    }

    @Test
    void aRequestNeedsNeitherTheControlPlaneNorTheObjectStore() throws IOException {
        long before = t.platform.storeCallsOfServers();
        for (int i = 0; i < 100; i++) {
            assertEquals(200, t.shop(t.acme, "GET", "/orders").status());
        }
        t.platform.stopControlPlane();
        t.platform.stopStore();
        for (int i = 0; i < 100; i++) {
            assertEquals(200, t.shop(t.acme, "GET", "/catalog/" + i).status());
            assertEquals(201, t.shop(t.acme, "POST", "/orders").status());
        }
        assertEquals(before, t.platform.storeCallsOfServers(), "300 requests and not one call to the store");
        assertEquals(0, t.platform.controlPlane().admin().answers().size(), "nor to the admin gateway");
    }

    @Test
    void theCustomerComesFromTheKeyAndFromNowhereElse() throws IOException {
        TestPlatform.Answer a = t.call(t.platform.customerAddress(), "GET", "/orders?customer=globex", t.acme, "",
                "X-Customer", "globex", "X-Request-Id", "my-id");
        assertEquals("acme", a.text("customer"));
        assertEquals("my-id", a.raw().headers().firstValue("X-Request-Id").orElseThrow());
        assertEquals(401, t.shop(null, "GET", "/orders").status());
        assertEquals(401, t.shop(publisher, "GET", "/orders").status(), "an operator is not a customer");
        assertEquals(413, t.call(t.platform.customerAddress(), "POST", "/orders", t.acme, "x".repeat(20_000)).status());
        assertEquals(404, t.shop(t.acme, "GET", "/orders/a.b").status());
        assertEquals(404, t.shop(t.acme, "GET", "/search").status());
        assertTrue(t.log.stream().noneMatch(line -> line.contains(t.acme)), "no key in the log");
    }

    @Test
    void aChangeGoesToTheFirstGroupAndThenToAll() throws IOException {
        assertEquals("1", t.admin(editor, "POST", "/admin/drafts", "").text("draft"));
        assertEquals(200, t.admin(editor, "POST", "/admin/drafts/1/changes",
                "{\"op\":\"set_switch\",\"name\":\"gift-cards\",\"on\":true}").status());
        assertEquals("true", t.admin(editor, "POST", "/admin/drafts/1/validate", "").text("valid"));
        assertEquals("role", t.admin(editor, "POST", "/admin/drafts/1/publish", "").text("reason"));
        assertEquals("2", t.admin(publisher, "POST", "/admin/drafts/1/publish", "{\"note\":\"gifts\"}")
                .text("version"));
        t.rounds();
        assertEquals("gift-cards", t.shop(0, "/catalog/7").text("features"));
        assertEquals("", t.shop(1, "/catalog/7").text("features"));
        for (int i = 0; i < 10; i++) {
            t.shop(0, "/catalog/gift-cards");
        }
        t.rounds(); // the report says that all is well
        t.rounds(); // the rollout controller has read it, and the next files are for everybody
        t.rounds();
        assertEquals("gift-cards", t.shop(1, "/catalog/7").text("features"));

        assertEquals("3", t.admin(publisher, "POST", "/admin/rollback", "{\"to\":1,\"expected\":2}").text("version"));
        t.rounds();
        assertEquals("", t.shop(0, "/catalog/7").text("features"));
        assertEquals("", t.shop(1, "/catalog/7").text("features"));
        assertEquals("3", t.admin(publisher, "GET", "/admin/settings", "").text("version"));
        String audit = t.admin(publisher, "GET", "/admin/audit", "").json().toString();
        assertTrue(audit.contains("403 role") && audit.contains("version 2 for all servers"), audit);
    }

    @Test
    void theStopListWorksWithoutTheControlPlane() throws IOException {
        t.platform.stopControlPlane();
        String door = t.platform.stopListAddress();
        String onCall = t.platform.stopListLogin();
        long stopped = t.call(door, "POST", "/stop", onCall, "{\"customer\":\"acme\"}").json().get("stopList").asLong();
        t.platform.servers().forEach(s -> assertTrue(s.agent().pollStopList()));
        assertEquals("key_stopped", t.shop(t.acme, "GET", "/orders").text("reason"));
        assertEquals(200, t.shop(t.platform.customerKeys().get("globex"), "GET", "/orders").status());

        assertTrue(t.call(door, "POST", "/allow", onCall, "{\"customer\":\"acme\"}").json().get("stopList").asLong()
                > stopped);
        t.platform.servers().forEach(s -> s.agent().pollStopList());
        assertEquals(200, t.shop(t.acme, "GET", "/orders").status());

        assertEquals(200, t.call(door, "POST", "/stop", onCall, "{\"key\":\"" + t.acme + "\"}").status());
        assertEquals(200, t.call(door, "POST", "/allow", onCall, "{\"unused\":true}").status());
        t.platform.servers().forEach(s -> s.agent().pollStopList());
        assertEquals("key_stopped", t.shop(t.acme, "GET", "/orders").text("reason"), "this key is still in use");
        assertEquals("login", t.call(door, "POST", "/stop", publisher, "{\"customer\":\"acme\"}").text("reason"),
                "each door has its own logins");
        assertEquals(404, t.call(door, "POST", "/stop", onCall, "{\"customer\":\"nobody\"}").status());
        assertEquals(400, t.call(door, "POST", "/allow", onCall, "{\"key\":\"x\"}").status());
        assertEquals(400, t.call(door, "POST", "/stop", onCall, "what?").status());
        assertTrue(t.log.stream().anyMatch(line -> line.contains("\"stop list\"") && line.contains("on-call")
                && line.contains("\"customer\":\"acme\"")));
        assertTrue(t.log.stream().anyMatch(line -> line.contains("\"stop list\"")
                && line.contains("\"outcome\":\"login\"")), "refused attempts are in the log as well");
    }

    @Test
    void anAddressThatCannotExistIsNotPublishedAndCostsNoRequest() throws IOException {
        String good = t.platform.database().newest().settings().backends().stream().filter(b -> b.name().equals(
                "orders")).findFirst().orElseThrow().addresses().getFirst();
        t.admin(editor, "POST", "/admin/drafts", "");
        for (String wrong : new String[] {"10.0.0.300:80", "10.0.0:80", "orders-1:99999"}) {
            t.admin(editor, "POST", "/admin/drafts/1/changes", "{\"op\":\"put_backend\",\"name\":\"orders\","
                    + "\"addresses\":\"" + wrong + "," + good + "\"}");
            assertEquals("false", t.admin(editor, "POST", "/admin/drafts/1/validate", "").text("valid"), wrong);
        }
        assertEquals(422, t.admin(publisher, "POST", "/admin/drafts/1/publish", "").status());
    }

    @Test
    void aQueryWithOtherCharactersReachesTheBackend() throws IOException {
        String[] server = t.platform.servers().get(0).address().split(":");
        try (Socket s = new Socket(server[0], Integer.parseInt(server[1]))) {
            s.getOutputStream().write(("GET /orders?name=\u00e9 HTTP/1.1\r\nHost: x\r\nConnection: close\r\n"
                    + "Authorization: Bearer " + t.acme + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            String answer = new String(s.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
            assertTrue(answer.startsWith("HTTP/1.1 200"), answer);
        }
    }

    @Test
    void aBackendServerDies() throws IOException {
        t.platform.stopBackend("orders-1");
        for (int i = 0; i < 40; i++) {
            assertEquals("orders-2", t.shop(t.acme, "POST", "/orders").text("server"));
        }
        assertFalse(t.platform.servers().get(0).gateway().openBreakers().isEmpty(), "nobody waits for it any more");
        t.platform.stopBackend("orders-2");
        TestPlatform.Answer a = t.shop(t.acme, "GET", "/orders");
        assertEquals(503, a.status());
        assertEquals("1", a.raw().headers().firstValue("Retry-After").orElseThrow());
        assertEquals(200, t.shop(t.acme, "GET", "/catalog/7").status(), "the other services are not affected");
    }

    @Test
    void healthAndMetricsShowEveryServer() throws IOException {
        t.shop(t.acme, "GET", "/orders");
        t.rounds();
        TestPlatform.Answer health = t.shop(null, "GET", "/health");
        assertEquals(200, health.status());
        assertEquals(3, health.json().get("servers").size());
        DataServer first = t.platform.servers().get(0);
        assertEquals("first", t.call(first.address(), "GET", "/health", null, "").text("group"));
        assertEquals("true", t.call(first.address(), "GET", "/ready", null, "").text("ready"));
        String metrics = new String(t.shop(null, "GET", "/metrics").raw().body(), StandardCharsets.UTF_8);
        for (String line : new String[] {
            "gateway_requests_total{server=\"gateway-1\",route=\"/orders\",status=\"200\"} 1",
            "gateway_ready{server=\"gateway-3\"} 1", "gateway_settings_version{server=\"gateway-1\",group=\"first\"} 1",
            "gateway_settings_rounds_total{server=\"gateway-2\",outcome=\"in_use\"} 2",
            "gateway_stop_list_version{server=\"gateway-2\"} 0", "gateway_open_breakers{server=\"gateway-2\"} 0",
            "gateway_request_seconds_count{server=\"gateway-2\"} 0", "settings_wanted_version{group=\"rest\"} 1",
            "publisher_rounds_total{publisher=\"1\",outcome=\"published\"} 2"}) {
            assertTrue(metrics.contains("\n" + line + "\n"), line + " is not in\n" + metrics);
        }
    }

    @Test
    void theFleetReportsItsVersions() throws IOException {
        t.rounds();
        String fleet = t.admin(editor, "GET", "/admin/fleet", "").json().toString();
        assertEquals(3, fleet.split("\"version\":1,").length - 1, fleet);
        // Without reports the control plane is blind, and nothing else happens.
        t.platform.stopStore();
        assertEquals("[]", t.admin(editor, "GET", "/admin/fleet", "").json().get("servers").toString());
        t.platform.servers().forEach(DataServer::round);
        assertEquals(200, t.shop(t.acme, "GET", "/orders").status());
    }

    @Test
    void aLoginIsStillGoodAfterARestartOfTheAdminSystem() throws IOException {
        t.platform.stopControlPlane();
        t.platform.startControlPlane();
        assertEquals(200, t.admin(editor, "GET", "/admin/versions", "").status());
    }
}
