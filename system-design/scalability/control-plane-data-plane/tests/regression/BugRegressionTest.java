package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.controlplane.FrontDoor;
import com.tutorials.controlplane.control.Fleet;
import com.tutorials.controlplane.control.Pointer;
import com.tutorials.controlplane.control.Publisher;
import com.tutorials.controlplane.control.Rejected;
import com.tutorials.controlplane.control.SettingsService;
import com.tutorials.controlplane.data.Agent;
import com.tutorials.controlplane.data.HopSigner;
import com.tutorials.controlplane.data.Live;
import com.tutorials.controlplane.data.MemoryDisk;
import com.tutorials.controlplane.data.Report;
import com.tutorials.controlplane.examples.World;
import com.tutorials.controlplane.http.Door;
import com.tutorials.controlplane.http.Http;
import com.tutorials.controlplane.settings.Check;
import com.tutorials.controlplane.settings.FileChecks;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.Refused;
import com.tutorials.controlplane.settings.Route;
import com.tutorials.controlplane.settings.Settings;
import com.tutorials.controlplane.settings.SettingsFile;
import com.tutorials.controlplane.support.StepHook;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import shared.History;

/**
 * Bugs that are easy to bring back. The name of each test says which one.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BugRegressionTest {

    @TempDir
    private Path dir;

    private int histories;
    private final World w = new World(Layout.small(), World.shop(40));
    private final Publisher publisher = w.publisher("publisher-1", StepHook.none());

    private byte[] file(long version, long bigDeletionAt, Settings s) {
        return SettingsFile.write(w.layout, Group.REST, version, w.clock.nowMs(), bigDeletionAt, s, w.key).bytes();
    }

    private Agent agent(MemoryDisk disk, byte[] image) {
        return w.agent("gateway-1", w.checks(Group.REST), disk, image);
    }

    @Test
    void aServerThatSleptThroughAConfirmedDeletionRefusesTheSettingsForEver() {
        publisher.cycle();
        Agent agent = agent(w.disk(), null);
        agent.start();
        // Version 2 deletes most customers, and an operator has confirmed it. Version 3 is an ordinary change.
        // The server hears of neither before version 3 is out.
        w.db.commit(1, World.shop(5), true, true, "pat", "cleaned up");
        w.commit(World.shop(6));
        publisher.cycle();
        assertEquals(Agent.Outcome.IN_USE, agent.poll());
        assertEquals(3, agent.live().version());
    }

    @Test
    void twoSmallDeletionsLockOutAServerThatMissedTheFirst() {
        publisher.cycle();
        Agent agent = agent(w.disk(), null);
        agent.start();
        // 40, then 25, then 13 customers: no step deletes half, but for this server both are one step.
        SettingsService service = new SettingsService(w.db, w.layout, () -> "", w.clock);
        long first = service.draft();
        for (int i = 26; i <= 40; i++) {
            service.change(first, Map.of("op", "remove_customer", "name", "c-" + i));
        }
        assertEquals(2, service.publish(first, false, true, "pat", ""));
        long second = service.draft();
        for (int i = 14; i <= 25; i++) {
            service.change(second, Map.of("op", "remove_customer", "name", "c-" + i));
        }
        Rejected asked = assertThrows(Rejected.class, () -> service.publish(second, false, true, "pat", ""));
        assertEquals("big_deletion", asked.reason());
        assertEquals(3, service.publish(second, true, true, "pat", ""));
        publisher.cycle();
        assertEquals(Agent.Outcome.IN_USE, agent.poll());
        assertEquals(3, agent.live().version());
        // From here on 13 is the measure and not 40.
        long third = service.draft();
        service.change(third, Map.of("op", "remove_customer", "name", "c-13"));
        assertEquals(4, service.publish(third, false, true, "pat", ""));
        assertEquals(3, w.db.newest().bigDeletionAt());
    }

    @Test
    void aVeryLongRoutePrefixOverflowsTheStack() {
        // 16 KB fit into one change. The pattern for prefixes calls itself once for each part of the text.
        SettingsService service = new SettingsService(w.db, w.layout, () -> "", w.clock);
        long d = service.draft();
        service.change(d, Map.of("op", "put_route", "prefix", "/a".repeat(8_000), "backend", "orders"));
        List<String> problems = service.problems(d);
        assertEquals(1, problems.size());
        assertTrue(problems.getFirst().endsWith("longer than 64 characters"));
    }

    @Test
    void requestsFromBeforeTheChangeSpeakForTheNewVersion() {
        // An idle server gets the new version. Its report must not claim that it has served anybody with it.
        publisher.cycle();
        World.Server s = w.server(agent(w.disk(), null));
        s.agent.start();
        for (int i = 0; i < 100; i++) {
            s.send(World.keyOf("c-1"), "GET", "/orders");
        }
        w.commit(World.shop(41));
        publisher.cycle();
        s.tick();
        Report report = new Fleet(w.store).reports().getFirst();
        assertEquals(2, report.version());
        assertEquals(0, report.requests());
    }

    @Test
    void aServerWithoutSettingsFromTheStoreIsComparedWithNothing() throws Exception {
        // Its own copy has 40 customers, the file in the store has 1. The cold start must notice.
        MemoryDisk disk = w.disk();
        disk.save(Agent.SETTINGS, file(1, 0, World.shop(40)));
        w.store.put("settings-rest-x", file(2, 0, World.shop(1)));
        w.store.put(Pointer.name(Group.REST), new Pointer("settings-rest-x", 1, 1, 2).bytes());
        Agent agent = agent(disk, null);
        assertTrue(agent.start());
        assertEquals(1, agent.live().version());
        assertEquals(Map.of(Check.SHRUNK, 1L), agent.refusals());
    }

    @Test
    void theNewVersionIsServedBeforeItIsOnTheDisk() {
        publisher.cycle();
        MemoryDisk disk = w.disk();
        Agent agent = agent(disk, null);
        agent.start();
        w.commit(World.shop(41));
        publisher.cycle();
        disk.setFull(true);
        assertEquals(Agent.Outcome.NOT_SAVED, agent.poll());
        assertEquals(1, agent.live().version(), "version 2 would be lost with the next restart");
        assertTrue(agent.problem().startsWith("disk: version 2 cannot be saved"), agent.problem());
        disk.setFull(false);
        assertEquals(Agent.Outcome.IN_USE, agent.poll());
        assertEquals(2, agent.live().version());
        assertEquals("", agent.problem());
    }

    @Test
    void theSettingsRunOutWhileTheControlPlaneIsAway() {
        publisher.cycle();
        World.Server s = w.server(agent(w.disk(), null));
        s.agent.start();
        w.store.setDown(true);
        w.clock.advance(400L * 24 * 3_600_000);
        s.agent.poll();
        assertEquals(200, s.send(World.keyOf("c-1"), "GET", "/orders").status(), "old settings are better than none");
        assertEquals(400L * 24 * 3_600_000, s.agent.ageMs());
    }

    @Test
    void oneRequestSeesTwoVersions() {
        // The settings change while the request is on its way: here, whenever the gateway asks for them again.
        Live old = new Live(read(1, World.shop(1)), Live.Source.STORE);
        Settings moved = World.shop(1).withRoute("/orders", new Route("/orders", "payments", ""));
        Live next = new Live(read(2, moved), Live.Source.STORE);
        AtomicReference<Live> live = new AtomicReference<>(old);
        World.Server s = w.server(() -> live.getAndSet(next));
        Http.Reply reply = s.send(World.keyOf("c-1"), "GET", "/orders");
        assertEquals(200, reply.status());
        assertEquals("1", reply.headers().get("X-Settings-Version"));
        assertEquals(1, w.lastCall.version());
        assertEquals("orders", w.lastCall.backend());
    }

    private SettingsFile read(long version, Settings s) {
        return SettingsFile.write(w.layout, Group.REST, version, 0, 0, s, w.key);
    }

    @Test
    void aSleepingPublisherWakesUpAndMovesThePointerBack() throws Exception {
        Publisher second = w.publisher("publisher-2", StepHook.none());
        int[] step = {0};
        Publisher.Outcome outcome = w.publisher("publisher-0", name -> {
            if (name.equals("the file is written aside") && ++step[0] == 2) {
                w.clock.advance(60_000);
                w.commit(World.shop(41));
                assertEquals(Publisher.Outcome.PUBLISHED, second.cycle());
            }
        }).cycle();
        assertEquals(Publisher.Outcome.OVERTAKEN, outcome);
        assertEquals(2, Pointer.parse(w.store.get(Pointer.name(Group.REST)).orElseThrow().bytes()).orElseThrow()
                .version());
    }

    @Test
    void aRollbackGetsTheOldNumberAndNoServerTakesIt() {
        publisher.cycle();
        Agent agent = agent(w.disk(), null);
        agent.start();
        w.commit(World.shop(41));
        publisher.cycle();
        agent.poll();
        long back = new SettingsService(w.db, w.layout, () -> "", w.clock).rollback(1, 2, "pat");
        publisher.cycle();
        assertEquals(Agent.Outcome.IN_USE, agent.poll());
        assertEquals(3, back);
        assertEquals(World.shop(40), agent.live().file().settings());
    }

    @Test
    void aRollbackToMuchSmallerSettingsIsRefusedByEveryServer() {
        World small = new World(Layout.small(), World.shop(4));
        Publisher p = small.publisher("publisher-1", StepHook.none());
        small.commit(World.shop(40));
        p.cycle();
        Agent agent = small.agent("gateway-1", small.checks(Group.REST), small.disk(), null);
        agent.start();
        new SettingsService(small.db, small.layout, () -> "", small.clock).rollback(1, 2, "pat");
        p.cycle();
        assertEquals(Agent.Outcome.IN_USE, agent.poll(), "asking for a rollback is a confirmation");
    }

    @Test
    void aRecordedCallIsSentOnceMoreToTheOtherServerOfTheSameService() {
        World.Server s = w.server(() -> new Live(read(1, World.shop(1)), Live.Source.STORE));
        assertEquals(201, s.send(World.keyOf("c-1"), "POST", "/orders").status());
        HopSigner.Call call = w.lastRecorded;
        for (String server : List.of("orders-1:80", "orders-2:80", "orders-3:80")) {
            assertEquals(401, w.straightTo(server, call, w.lastSignature).status(), server);
        }
    }

    @Test
    void aFileOfTheFirstGroupIsShownToAllOthers() throws Exception {
        publisher.cycle();
        Agent agent = agent(w.disk(), null);
        agent.start();
        w.db.commit(1, World.shop(41), false, false, "pat", "being tried out");
        publisher.cycle();
        w.store.put(Pointer.name(Group.REST), w.store.get(Pointer.name(Group.FIRST)).orElseThrow().bytes());
        assertEquals(Agent.Outcome.REFUSED, agent.poll());
        assertEquals(Map.of(Check.GROUP, 1L), agent.refusals());
    }

    @Test
    void bytesInUnusedSlotsAreIgnoredInsteadOfRefused() {
        byte[] bytes = file(2, 0, World.shop(3));
        // The last customer slot. The settings that one reads are right, and still somebody is hiding something.
        bytes[128 + 8 * 128 + 16 * 128 + 199 * 128 + 5] = 1;
        FileChecks checks = w.checks(Group.REST).without(EnumSet.of(Check.CHECKSUM, Check.SIGNATURE));
        assertEquals(Check.SCHEMA, assertThrows(Refused.class,
                () -> checks.check(bytes, null)).check());
    }

    @Test
    void aPointerLeadsOutOfTheSettings() {
        for (String object : List.of("../../etc/passwd", "stop-list", "report-gateway-1")) {
            assertTrue(Pointer.parse(new Pointer(object, 1, 1, 1).bytes()).isEmpty(), object);
        }
    }

    @Test
    void aBrokenStoreIsAskedMoreOftenThanAHealthyOne() {
        Agent agent = agent(w.disk(), file(1, 0, World.shop(3)));
        agent.start();
        w.store.setDown(true);
        for (int i = 0; i < 100; i++) {
            long calls = w.store.calls();
            agent.poll();
            assertEquals(calls + 1, w.store.calls(), "one attempt per round");
            long delay = agent.nextDelayMs();
            assertTrue(delay >= 4_000 && delay <= 6_000, "a delay of " + delay);
        }
    }

    @Test
    void aDamagedReportStopsTheControlPlane() throws Exception {
        w.store.put("report-gateway-1", "{\"server\":".getBytes(StandardCharsets.UTF_8));
        w.store.put("report-gateway-2", "{\"server\":\"x\"}".getBytes(StandardCharsets.UTF_8));
        w.agent("gateway-3", w.checks(Group.REST), w.disk(), null).report(new long[] {7, 1, 0});
        List<Report> reports = new Fleet(w.store).reports();
        assertEquals(1, reports.size());
        assertEquals("gateway-3", reports.getFirst().server());
    }

    @Test
    void theRandomHistoriesFindWhatTheyLookFor() throws Exception {
        assertEquals(0, fails(true, Set.of()), "with everything in place no history fails");
        assertTrue(fails(false, Set.of()) > 0, "without compare-and-set some pointer must go back");
        assertTrue(fails(true, EnumSet.of(Check.VERSION)) > 0, "without this check some server must go back");
        assertTrue(fails(true, EnumSet.of(Check.CHECKSUM, Check.SIGNATURE)) > 0,
                "without these checks some server must take a damaged file");
    }

    private int fails(boolean careful, Set<Check> missing) throws Exception {
        int failed = 0;
        for (int seed = 0; seed < 25; seed++) {
            try {
                new History(seed, Files.createDirectory(dir.resolve("h-" + ++histories)), careful, missing).play();
            } catch (AssertionError e) {
                failed++;
            }
        }
        return failed;
    }

    @Test
    void aRequestOnlyKnowsTheAddressesFromBeforeAllServersRestarted() throws Exception {
        Door gone = new Door(0, 10, r -> null);
        String old = gone.address();
        gone.close();
        AtomicReference<List<String>> servers = new AtomicReference<>();
        try (Door restarted = new Door(0, 10, r -> Http.Reply.text(200, "served"));
             Door dies = new Door(0, 10, r -> {
                 // While it holds the request, every server gets a new address.
                 servers.set(List.of(restarted.address()));
                 return null;
             })) {
            servers.set(List.of(dies.address(), old));
            FrontDoor front = new FrontDoor(servers::get, 30_000);
            assertEquals("served", front.handle(new Http.Request("GET", "/x", "", n -> null, new byte[0])).text());
        }
    }

    @Test
    void aServerWithoutSettingsAnswersAsIfNobodyWereACustomer() {
        World.Server s = w.server(agent(w.disk(), null));
        w.store.setDown(true);
        assertFalse(s.agent.start());
        assertNull(s.agent.live());
        // 503 sends the caller to another server. 401 would tell a good customer that the key is wrong.
        assertEquals(503, s.send(World.keyOf("c-1"), "GET", "/orders").status());
    }
}
