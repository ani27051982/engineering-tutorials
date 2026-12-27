package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.controlplane.FrontDoor;
import com.tutorials.controlplane.backend.ShopBackend;
import com.tutorials.controlplane.control.Pointer;
import com.tutorials.controlplane.control.StopListTool;
import com.tutorials.controlplane.data.Agent;
import com.tutorials.controlplane.data.BackendCaller;
import com.tutorials.controlplane.data.BackendCaller.Why;
import com.tutorials.controlplane.data.DataGateway;
import com.tutorials.controlplane.data.FileDisk;
import com.tutorials.controlplane.data.HopSigner;
import com.tutorials.controlplane.data.HttpBackendCaller;
import com.tutorials.controlplane.data.Live;
import com.tutorials.controlplane.data.MemoryDisk;
import com.tutorials.controlplane.data.Report;
import com.tutorials.controlplane.examples.World;
import com.tutorials.controlplane.http.Door;
import com.tutorials.controlplane.http.Http;
import com.tutorials.controlplane.settings.ApiKey;
import com.tutorials.controlplane.settings.Backend;
import com.tutorials.controlplane.settings.Check;
import com.tutorials.controlplane.settings.Customer;
import com.tutorials.controlplane.settings.FeatureSwitch;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.Settings;
import com.tutorials.controlplane.settings.SettingsFile;
import com.tutorials.controlplane.support.CrashPlan;
import com.tutorials.controlplane.support.Hashing;
import com.tutorials.controlplane.support.SimulatedCrash;
import com.tutorials.controlplane.support.StepHook;
import com.tutorials.controlplane.support.VirtualClock;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The data side: agents and their disks, the request path, signed calls, breakers, the balancer.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DataPlaneTest {

    @TempDir
    private Path dir;
    private final World w = new World(Layout.small(), World.shop(3));

    private byte[] file(long version, Settings s) {
        return SettingsFile.write(w.layout, Group.REST, version, w.clock.nowMs(), 0, s, w.key).bytes();
    }

    private void publish() {
        w.publisher("publisher-1", StepHook.none()).cycle();
    }

    // ---- disks ----------------------------------------------------------------------------------

    @Test
    void aSaveIsCompleteOrNotThere() throws IOException {
        byte[] old = {1, 2, 3, 4};
        byte[] next = {5, 6, 7, 8, 9};
        for (int step = 1; step <= 3; step++) {
            Path folder = dir.resolve("disk-" + step);
            new FileDisk(folder, StepHook.none()).save("x", old);
            CrashPlan crash = new CrashPlan(step);
            assertThrows(SimulatedCrash.class, () -> new FileDisk(folder, crash).save("x", next));
            FileDisk after = new FileDisk(folder, StepHook.none());
            assertArrayEquals(step < 3 ? old : next, after.load("x", 100).orElseThrow(), crash.trace().toString());
            after.save("x", next);
            assertArrayEquals(next, after.load("x", 100).orElseThrow(), "what was left behind is in nobody's way");
        }
        FileDisk disk = new FileDisk(dir.resolve("disk-1"), StepHook.none());
        assertEquals(4, disk.load("x", 3).orElseThrow().length, "one byte more than allowed, so that it is noticed");
        assertTrue(disk.load("y", 3).isEmpty());
    }

    // ---- the agent ------------------------------------------------------------------------------

    @Test
    void aColdStartTakesTheNewestGoodFile() throws IOException {
        w.commit(World.shop(4));
        w.commit(World.shop(5));
        publish(); // version 3
        byte[][] files = {file(1, World.shop(3)), file(2, World.shop(4)), file(9, World.shop(6))};
        // the disk, the image, and what the server has then
        Object[][] cases = {{null, null, 3L, Live.Source.STORE}, {files[1], files[0], 3L, Live.Source.STORE},
            {files[2], files[1], 9L, Live.Source.DISK}, {files[1], files[2], 9L, Live.Source.IMAGE}};
        for (Object[] c : cases) {
            MemoryDisk disk = w.disk();
            if (c[0] != null) {
                disk.save(Agent.SETTINGS, (byte[]) c[0]);
            }
            Agent agent = w.agent("a", w.checks(Group.REST), disk, (byte[]) c[1]);
            assertTrue(agent.start());
            assertEquals(c[2], agent.live().version());
            assertEquals(c[3], agent.live().source());
            assertArrayEquals(agent.live().file().bytes(), disk.load(Agent.SETTINGS, 0).orElseThrow(), "it is saved");
        }
    }

    @Test
    void aRoundSaysWhatCameOfIt() throws IOException {
        Agent agent = w.agent("a", w.checks(Group.REST), w.disk(), null);
        assertFalse(agent.start());
        assertEquals("store: there is no settings file", agent.problem());
        assertEquals(0, agent.ageMs());
        w.store.put(Pointer.name(Group.REST), new Pointer("settings-gone", 1, 1, 1).bytes());
        assertEquals(Agent.Outcome.NO_FILE, agent.poll());
        w.store.put(Pointer.name(Group.REST), new byte[] {0});
        assertEquals(Agent.Outcome.NO_FILE, agent.poll());
        publish();
        assertEquals(Agent.Outcome.IN_USE, agent.poll());
        assertEquals("", agent.problem());
        w.store.damageReads(b -> b.length > 1_000 ? new byte[7] : b);
        assertEquals(Agent.Outcome.REFUSED, agent.poll());
        assertEquals("store: format: 7 bytes instead of " + w.layout.fileSize(), agent.problem());
        assertEquals(1, agent.live().version());
        assertEquals(Map.of(Agent.Outcome.IN_USE, 1L, Agent.Outcome.NO_FILE, 3L, Agent.Outcome.REFUSED, 1L),
                agent.rounds());
        w.clock.advance(5_000);
        assertEquals(5_000, agent.ageMs());
    }

    @Test
    void theStopListIsKeptAcrossARestart() {
        publish();
        MemoryDisk disk = w.disk();
        Agent agent = w.agent("a", w.checks(Group.REST), disk, null);
        agent.start();
        assertEquals(Set.of(), agent.stopped());
        assertEquals(0, agent.stopListVersion());
        StopListTool tool = new StopListTool(w.store, w.stopListKey, w.clock, w.checks(Group.REST));
        tool.stopKey("x");
        assertTrue(agent.pollStopList());

        w.store.setDown(true);
        assertFalse(agent.pollStopList());
        Agent again = w.agent("a", w.checks(Group.REST), disk, null);
        again.start();
        assertEquals(Set.of(Hashing.sha256Hex("x")), again.stopped());
        assertEquals(World.START, again.stopListVersion());

        w.store.setDown(false);
        tool.stopKey("y");
        disk.setFull(true);
        assertFalse(again.pollStopList(), "it could not be saved");
        assertEquals(2, again.stopped().size(), "and is used all the same: a key that shall stop must stop");
        w.store.damageReads(b -> new byte[3]);
        assertFalse(again.pollStopList());
        assertTrue(again.problem().startsWith("stop list: format"), again.problem());
        assertEquals(2, again.stopped().size());
    }

    @Test
    void reportsAreOptional() throws IOException {
        Agent agent = w.agent("a", w.checks(Group.REST), w.disk(), null);
        agent.report(new long[3]);
        publish();
        agent.start();
        agent.report(new long[] {12, 3, 2});
        Report r = Report.parse(w.store.get("report-a").orElseThrow().bytes()).orElseThrow();
        assertEquals(new Report("a", Group.REST, 1, 12, 3, 2, "", w.clock.nowMs()), r);
        w.store.setDown(true);
        agent.report(new long[] {13, 3, 2});
        assertTrue(Report.parse("{\"server\":7}".getBytes(StandardCharsets.UTF_8)).isEmpty());
        assertTrue(Report.parse("{}".getBytes(StandardCharsets.UTF_8)).isEmpty());
        assertTrue(Report.parse(r.text().replace("REST", "ALL").getBytes(StandardCharsets.UTF_8)).isEmpty());
        assertEquals("a", agent.config().server());
    }

    // ---- the request path -----------------------------------------------------------------------

    /** A gateway with a backend that does what the test says. */
    private DataGateway gateway(Settings s, BackendCaller backend, List<String> log) {
        Live live = new Live(SettingsFile.write(w.layout, Group.REST, 1, 0, 0, s, w.key), Live.Source.STORE);
        int[] id = {0};
        return new DataGateway(() -> live, Set::of, backend, new HopSigner(List.of(new byte[] {1}), w.clock), w.clock,
                () -> "id-" + ++id[0], log::add, 2_000);
    }

    private static Http.Request request(String method, String path, String key) {
        return new Http.Request(method, path, "", n -> n.equals("Authorization") ? "Bearer " + key : null,
                new byte[0]);
    }

    private Http.Reply get(DataGateway g, String path) {
        return g.handle(request("GET", path, World.keyOf("c-1")));
    }

    @Test
    void everyRefusalHasItsStatusAndReason() {
        Settings s = World.shop(2).withCustomer("slow", new Customer("slow", "basic", 1, new ApiKey(
                Hashing.sha256Hex("slow"), 0), null)).withCustomer("over", new Customer("over", "basic", 1,
                new ApiKey(Hashing.sha256Hex("over"), World.START - 1), new ApiKey(Hashing.sha256Hex("older"),
                World.START + 9_000)));
        List<String> log = new ArrayList<>();
        DataGateway g = gateway(s, (address, call, signature, timeoutMs) -> Http.Reply.text(200, "ok"), log);
        assertEquals(200, g.handle(request("GET", "/orders", "slow")).status());
        Http.Reply limited = g.handle(request("GET", "/orders", "slow"));
        assertEquals(429, limited.status());
        assertEquals("1", limited.headers().get("Retry-After"));
        assertTrue(g.handle(request("GET", "/orders", "over")).text().contains("key_expired"));
        assertEquals(200, g.handle(request("GET", "/orders", "older")).status(), "the other key of the same customer");
        assertEquals(405, g.handle(request("PATCH", "/orders", "slow")).status());
        assertEquals(404, get(g, "/orders/%2e%2e/admin").status());
        assertEquals(404, get(g, "/catalog/../orders").status());
        // c-1 has sent two requests, both to paths that do not exist; keys and floods are counted by themselves.
        assertArrayEquals(new long[] {7, 3, 2}, g.sinceLastChange());
        assertEquals(2, g.answers().get("route=\"/orders\",status=\"200\""));
        assertTrue(log.getFirst().contains("\"requestId\":\"id-1\"")
                && log.getFirst().contains("\"customer\":\"slow\""),
                log.getFirst());
    }

    @Test
    void aReadIsSentToTheNextServerAndAnOrderIsNot() {
        List<String> asked = new ArrayList<>();
        Why[] why = {Why.NOT_SENT};
        DataGateway g = gateway(World.shop(1), (address, call, signature, timeoutMs) -> {
            asked.add(address);
            if (address.equals("orders-1:80")) {
                throw new BackendCaller.Failed(why[0], "no luck");
            }
            return Http.Reply.text(200, "ok");
        }, new ArrayList<>());
        assertEquals(200, get(g, "/orders").status());
        assertEquals(List.of("orders-1:80", "orders-2:80"), asked);
        assertEquals(200, get(g, "/orders").status(), "the next request begins with the other server");
        assertEquals(3, asked.size());
        assertEquals(200, g.handle(request("POST", "/orders", World.keyOf("c-1"))).status(), "it was never sent");
        assertEquals(200, get(g, "/orders").status());
        why[0] = Why.BROKEN;
        Http.Reply order = g.handle(request("POST", "/orders", World.keyOf("c-1")));
        assertEquals(502, order.status(), "nobody knows whether the order was taken");
        get(g, "/orders");
        assertEquals(200, get(g, "/orders").status(), "a read may go to the next one");
        why[0] = Why.TIMEOUT;
        assertEquals(200, get(g, "/orders").status());
        assertEquals(504, get(g, "/orders").status());
    }

    @Test
    void aServerThatFailsIsLeftAloneForTwoSeconds() {
        int[] asked = {0};
        boolean[] works = {false};
        DataGateway g = gateway(World.shop(1).withBackend("orders", new Backend("orders",
                List.of("orders-1:80"))), (address, call, signature, timeoutMs) -> {
                    asked[0]++;
                    return Http.Reply.text(works[0] ? 200 : 500, "");
                }, new ArrayList<>());
        for (int i = 0; i < 5; i++) {
            assertEquals(500, get(g, "/orders").status(), "its own answer goes through");
        }
        assertEquals(503, get(g, "/orders").status());
        assertEquals(5, asked[0], "the sixth request does not reach it");
        assertEquals(List.of("orders-1:80"), g.openBreakers());
        w.clock.advance(2_000);
        assertEquals(500, get(g, "/orders").status(), "one may try");
        assertEquals(503, get(g, "/orders").status());
        works[0] = true;
        w.clock.advance(2_000);
        assertEquals(200, get(g, "/orders").status());
        assertEquals(200, get(g, "/orders").status());
        assertEquals(List.of(), g.openBreakers());
    }

    @Test
    void theTimeIsForAllAttemptsTogether() {
        List<Long> left = new ArrayList<>();
        DataGateway g = gateway(World.shop(1), (address, call, signature, timeoutMs) -> {
            left.add(timeoutMs);
            w.clock.advance(left.size() == 1 ? 1_500 : 600);
            throw new BackendCaller.Failed(Why.BROKEN, "slow and broken");
        }, new ArrayList<>());
        assertEquals(503, get(g, "/orders").status());
        assertEquals(List.of(2_000L, 500L), left);
        left.clear();
        left.add(0L);
        DataGateway late = gateway(World.shop(1), (address, call, signature, timeoutMs) -> {
            w.clock.advance(2_000);
            throw new BackendCaller.Failed(Why.NOT_SENT, "took its time");
        }, new ArrayList<>());
        assertEquals(504, get(late, "/orders").status());
    }

    @Test
    void breakersOfOldServersAreForgotten() {
        DataGateway g = gateway(World.shop(1), (address, call, signature, timeoutMs) -> Http.Reply.text(500, ""),
                new ArrayList<>());
        for (int i = 0; i < 10; i++) {
            get(g, "/orders");
        }
        assertEquals(2, g.openBreakers().size());
        g.forgetOldServers(new Live(SettingsFile.write(w.layout, Group.REST, 2, 0, 0, World.shop(1), w.key),
                Live.Source.STORE));
        assertEquals(2, g.openBreakers().size());
        g.forgetOldServers(new Live(SettingsFile.write(w.layout, Group.REST, 2, 0, 0, World.shop(1).withBackend(
                "orders", null), w.key), Live.Source.STORE));
        assertEquals(0, g.openBreakers().size());
    }

    @Test
    void countsBeginAgainWithANewVersion() {
        publish();
        World.Server s = w.server(w.agent("a", w.checks(Group.REST), w.disk(), null));
        s.agent.start();
        s.send(World.keyOf("c-1"), "GET", "/nothing");
        assertArrayEquals(new long[] {1, 1, 0}, s.gateway.sinceLastChange());
        w.commit(World.shop(4));
        publish();
        s.tick();
        s.tick();
        s.send(World.keyOf("c-1"), "GET", "/orders");
        assertArrayEquals(new long[] {1, 0, 0}, s.gateway.sinceLastChange());
    }

    @Test
    void aBugIsAnsweredCountedAndLogged() {
        List<String> log = new ArrayList<>();
        DataGateway g = gateway(World.shop(1), (address, call, signature, timeoutMs) -> {
            throw new IllegalStateException("a bug");
        }, log);
        Http.Reply reply = get(g, "/orders");
        assertEquals(500, reply.status());
        assertTrue(reply.text().contains("\"reason\":\"internal\""), reply.text());
        assertFalse(reply.text().contains("a bug"), "that is only for the log");
        assertArrayEquals(new long[] {1, 1, 0}, g.sinceLastChange());
        assertEquals(1, g.answers().get("route=\"/orders\",status=\"500\""));
        assertTrue(log.getFirst().contains("a bug") && log.getLast().contains("\"status\":500"), log.toString());
    }

    @Test
    void theLongestRouteWinsAndASwitchCanCloseIt() {
        Settings on = World.shop(1).withSwitch("gift-cards", new FeatureSwitch("gift-cards", true));
        Live live = new Live(SettingsFile.write(w.layout, Group.REST, 1, 0, 0, on, w.key), Live.Source.DISK);
        assertEquals("/catalog/gift-cards", live.route("/catalog/gift-cards/7").prefix());
        assertEquals("/catalog", live.route("/catalog/gift").prefix());
        assertNull(live.route("/"));
        assertEquals(List.of("gift-cards"), live.features());
        Live off = new Live(SettingsFile.write(w.layout, Group.REST, 1, 0, 0, World.shop(1), w.key),
                Live.Source.DISK);
        assertEquals("/catalog", off.route("/catalog/gift-cards/7").prefix());
    }

    // ---- signed calls ---------------------------------------------------------------------------

    private HopSigner.Call call(String address, String nonce, long at) {
        return new HopSigner.Call("orders", address, "GET", "/orders", "acme", "gold", "", "r", 1, at, nonce,
                new byte[0]);
    }

    @Test
    void aCallIsGoodOnceForOneReceiverAndForTenSeconds() {
        VirtualClock clock = new VirtualClock(100_000);
        HopSigner gateway = new HopSigner(List.of(new byte[] {1}), clock);
        HopSigner backend = new HopSigner(List.of(new byte[] {2}, new byte[] {1}), clock);
        HopSigner.Call call = call("a:1", "n1", 100_000);
        String signature = gateway.sign(call);
        assertTrue(backend.check(call, signature), "the old key is still accepted");
        assertFalse(backend.check(call, signature), "the second time");
        assertFalse(backend.check(call("b:1", "n1", 100_000), signature), "another receiver");
        assertFalse(backend.check(call, null));
        assertFalse(backend.check(call, "zz"));
        HopSigner.Call future = call("a:1", "n2", 110_000);
        assertTrue(backend.check(future, gateway.sign(future)), "a clock that is ten seconds ahead");
        clock.advance(20_000);
        assertFalse(backend.check(future, gateway.sign(future)), "still remembered while it is not too old");
        clock.advance(1);
        assertFalse(backend.check(call, signature), "too old");
        clock.advance(20_000);
        HopSigner.Call later = call("a:1", "n1", clock.nowMs());
        assertTrue(backend.check(later, gateway.sign(later)), "a number may come back after a long time");
    }

    @Test
    void aBackendKnowsOnlyItsOwnPathsAndGateways() throws IOException {
        HopSigner signer = new HopSigner(List.of(new byte[] {1}), w.clock);
        ShopBackend orders = new ShopBackend("orders", "orders-1", new HopSigner(List.of(new byte[] {1}), w.clock),
                () -> "x");
        try (Door door = new Door(0, 1_000, orders::handle)) {
            HttpBackendCaller http = new HttpBackendCaller(30_000);
            HopSigner.Call ok = new HopSigner.Call("orders", "x", "POST", "/orders?a=1", "acme", "gold", "f", "r", 7,
                    w.clock.nowMs(), "n1", new byte[] {5});
            Http.Reply reply = http.call(door.address(), ok, signer.sign(ok), 30_000);
            assertEquals(201, reply.status());
            assertTrue(reply.text().contains("\"id\":\"acme-1\""), reply.text());
            HopSigner.Call wrongPath = new HopSigner.Call("orders", "x", "GET", "/ordersx", "acme", "gold", "f", "r", 7,
                    w.clock.nowMs(), "n2", new byte[0]);
            assertEquals(404, http.call(door.address(), wrongPath, signer.sign(wrongPath), 30_000).status());
            assertEquals(401, http.call(door.address(), wrongPath, "none", 30_000).status());
            assertEquals(401, orders.answer(new HopSigner.Call("catalog", "x", "GET", "/orders", "", "", "", "", 1,
                    w.clock.nowMs(), "n3", new byte[0]), "").status());
            assertEquals(401, orders.handle(new Http.Request("GET", "/orders", "", n -> null, new byte[0])).status());
        }
    }

    @Test
    void theCallerTellsNotSentFromBrokenFromTooSlow() throws IOException {
        HttpBackendCaller http = new HttpBackendCaller(30_000);
        HopSigner.Call call = call("x", "n", 0);
        Door closed = new Door(0, 10, r -> null);
        String address = closed.address();
        // The handler gives no answer at all, so the server closes the connection.
        assertEquals(Why.BROKEN, failed(http, address, call, 30_000));
        closed.close();
        assertEquals(Why.NOT_SENT, failed(http, address, call, 30_000));
        CountDownLatch never = new CountDownLatch(1);
        try (Door slow = new Door(0, 10, r -> {
            try {
                never.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return Http.Reply.text(200, "");
        })) {
            assertEquals(Why.TIMEOUT, failed(http, slow.address(), call, 50));
            never.countDown();
        }
        for (String impossible : List.of("10.0.0.300:80", "10.0.0:80", "orders-1:99999")) {
            assertEquals(Why.NOT_SENT, failed(http, impossible, call, 30_000), impossible);
        }
    }

    private static Why failed(HttpBackendCaller http, String address, HopSigner.Call call, long timeoutMs) {
        return assertThrows(BackendCaller.Failed.class, () -> http.call(address, call, "", timeoutMs)).why();
    }

    // ---- the load balancer ----------------------------------------------------------------------

    @Test
    void theBalancerLooksForAServerThatCanAnswer() throws IOException {
        Door dead = new Door(0, 10, r -> null);
        String nobody = dead.address();
        dead.close();
        int[] broken = {0};
        try (Door starting = new Door(0, 10, r -> Http.Reply.json(503, Map.of("reason", "not_ready")));
             Door breaks = new Door(0, 10, r -> {
                 broken[0]++;
                 return null;
             });
             Door good = new Door(0, 10, r -> new Http.Reply(200, "text/plain", r.query().getBytes(
                     StandardCharsets.UTF_8), Map.of("X-Settings-Version", "7", "X-Internal", "secret")));
             Door busy = new Door(0, 10, r -> Http.Reply.json(503, Map.of("reason", "no_answer")))) {
            FrontDoor front = new FrontDoor(() -> List.of(nobody, starting.address(), breaks.address(),
                    good.address()), 30_000);
            Http.Reply reply = front.handle(new Http.Request("GET", "/x", "a=b", n -> null, new byte[0]));
            assertEquals("a=b", reply.text());
            assertEquals(Map.of("X-Settings-Version", "7"), reply.headers());
            assertEquals(502, front.handle(request("POST", "/x", "k")).status(), "an order is not sent twice");
            assertTrue(broken[0] >= 2);
            assertEquals(404, front.handle(request("GET", "/x y", "k")).status());
            FrontDoor none = new FrontDoor(() -> List.of(nobody, starting.address()), 30_000);
            Http.Reply nothing = none.handle(request("POST", "/x", "k"));
            assertTrue(nothing.text().contains("no_server"));
            assertEquals(Map.of("Retry-After", "1"), nothing.headers());
            assertEquals(405, front.handle(request("CONNECT", "/x", "k")).status());
            FrontDoor honest = new FrontDoor(() -> List.of(busy.address(), good.address()), 30_000);
            assertEquals(503, honest.handle(request("GET", "/x", "k")).status(), "this server has worked on it");
        }
    }

    @Test
    void aFullDiskDoesNotKeepAServerFromStarting() {
        publish();
        for (boolean copy : new boolean[] {true, false}) {
            for (boolean storeAway : new boolean[] {false, true}) {
                MemoryDisk disk = w.disk();
                if (copy) {
                    w.agent("a", w.checks(Group.REST), disk, null).start();
                }
                disk.setFull(true);
                w.store.setDown(storeAway);
                // A new release: its image is newer than the copy on the disk, and nothing can be saved.
                Agent agent = w.agent("a", w.checks(Group.REST), disk, file(2, World.shop(4)));
                assertTrue(agent.start(), "it has a good file");
                assertEquals(copy ? Live.Source.DISK : Live.Source.IMAGE, agent.live().source());
                w.store.setDown(false);
            }
        }
    }

    @Test
    void aDamagedDiskIsRefusedAndReplaced() {
        publish();
        MemoryDisk disk = w.disk();
        w.agent("a", w.checks(Group.REST), disk, null).start();
        disk.damage(Agent.SETTINGS);
        Agent agent = w.agent("a", w.checks(Group.REST), disk, null);
        assertTrue(agent.start());
        assertEquals(Map.of(Check.CHECKSUM, 1L), agent.refusals());
        w.store.setDown(true);
        Agent again = w.agent("a", w.checks(Group.REST), disk, null);
        assertTrue(again.start(), "the copy on disk is good again");
        assertEquals(Live.Source.DISK, again.live().source());
    }
}
