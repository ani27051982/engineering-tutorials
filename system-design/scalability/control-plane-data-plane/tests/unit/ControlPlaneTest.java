package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.controlplane.control.AdminGateway;
import com.tutorials.controlplane.control.AdminTokens;
import com.tutorials.controlplane.control.AuditLog;
import com.tutorials.controlplane.control.Fleet;
import com.tutorials.controlplane.control.Pointer;
import com.tutorials.controlplane.control.Publisher;
import com.tutorials.controlplane.control.Rejected;
import com.tutorials.controlplane.control.Role;
import com.tutorials.controlplane.control.Rollout;
import com.tutorials.controlplane.control.SettingsDatabase;
import com.tutorials.controlplane.control.SettingsService;
import com.tutorials.controlplane.control.StopListTool;
import com.tutorials.controlplane.data.Report;
import com.tutorials.controlplane.examples.World;
import com.tutorials.controlplane.http.Http;
import com.tutorials.controlplane.settings.Customer;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.StopList;
import com.tutorials.controlplane.settings.TrustedKeys;
import com.tutorials.controlplane.store.ObjectStore;
import com.tutorials.controlplane.store.StoreException;
import com.tutorials.controlplane.store.StoredObject;
import com.tutorials.controlplane.support.Hashing;
import com.tutorials.controlplane.support.Json;
import com.tutorials.controlplane.support.StepHook;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * The admin side: logins, drafts, versions, leases, publishers, the rollout and the stop list tool.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ControlPlaneTest {

    private final World w = new World(Layout.small(), World.shop(20));
    private int keys;
    private final SettingsService service = new SettingsService(w.db, w.layout, () -> "new-key-" + ++keys, w.clock);
    private final AdminTokens tokens = new AdminTokens(new byte[32], w.clock);
    private final AuditLog audit = new AuditLog(w.clock);
    private final AdminGateway admin = new AdminGateway(tokens, w.db, service, new Fleet(w.store), audit, w.clock);
    private final String pat = tokens.issue("pat", Role.PUBLISHER, 3_600_000);

    private Http.Reply call(String token, String method, String path, String body) {
        w.clock.advance(100);
        return admin.handle(new Http.Request(method, path, "", n -> token == null ? null : "Bearer " + token,
                body.getBytes(StandardCharsets.UTF_8)));
    }

    private static void rejected(int status, String reason, Executable call) {
        Rejected e = assertThrows(Rejected.class, call);
        assertEquals(status + " " + reason, e.status() + " " + e.reason(), e.getMessage());
    }

    // ---- logins and the gateway -----------------------------------------------------------------

    @Test
    void onlyOwnTokensAreAccepted() {
        assertEquals(new AdminTokens.Operator("pat", Role.PUBLISHER), tokens.check(pat));
        String[] half = pat.split("\\.");
        String other = new AdminTokens(new byte[] {1}, w.clock).issue("pat", Role.PUBLISHER, 1_000);
        for (String bad : new String[] {null, "", "x", half[0], half[0] + ".", half[0] + "." + half[1] + ".x",
            tokens.issue("eve", Role.VIEWER, 1_000).split("\\.")[0] + "." + half[1], other}) {
            rejected(401, "login", () -> tokens.check(bad));
        }
        w.clock.advance(3_600_000);
        rejected(401, "login_expired", () -> tokens.check(pat));
    }

    @Test
    void rolesLimitWhatAnOperatorMayDo() {
        String viewer = tokens.issue("vera", Role.VIEWER, 3_600_000);
        String editor = tokens.issue("eddie", Role.EDITOR, 3_600_000);
        assertEquals(200, call(viewer, "GET", "/admin/settings", "").status());
        assertEquals(200, call(viewer, "GET", "/admin/versions", "").status());
        assertEquals(403, call(viewer, "POST", "/admin/drafts", "").status());
        assertEquals(200, call(editor, "POST", "/admin/drafts", "").status());
        for (String path : List.of("/admin/drafts/1/publish", "/admin/rollback", "/admin/promote", "/admin/skip")) {
            assertEquals(403, call(editor, "POST", path, "").status(), path);
        }
        assertEquals(401, call(null, "POST", "/admin/drafts", "").status());
        assertEquals(List.of("403 role", "200 ok", "403 role", "403 role", "403 role", "403 role", "401 login"),
                audit.entries().stream().map(AuditLog.Entry::outcome).toList(), "reads are not in the audit log");
        assertEquals("unknown", audit.entries().getLast().who());
        assertEquals(Map.of(200, 3L, 401, 1L, 403, 5L), admin.answers());
    }

    @Test
    void theGatewayRefusesWhatItDoesNotKnow() {
        for (String path : List.of("/", "/admin", "/other/settings", "/admin/nothing", "/admin/settings/1",
                "/admin/drafts/1/changes/2/3")) {
            assertEquals(404, call(pat, "GET", path, "").status(), path);
        }
        assertEquals(404, call(pat, "POST", "/admin/drafts/1/nothing", "").status());
        assertEquals(404, call(pat, "POST", "/admin/drafts/x/validate", "").status());
        assertEquals(404, call(pat, "POST", "/admin/drafts/9/validate", "").status());
        assertEquals(400, call(pat, "POST", "/admin/rollback", "{\"to\":\"1\"}").status());
        assertEquals(400, call(pat, "POST", "/admin/rollback", "nonsense").status());
        assertEquals(413, call(pat, "POST", "/admin/drafts", "x".repeat(AdminGateway.MAX_BODY + 1)).status());
        int last = 200;
        for (int i = 0; i < 30 && last == 200; i++) {
            last = admin.handle(new Http.Request("GET", "/admin/settings", "", n -> "Bearer " + pat, new byte[0]))
                    .status();
        }
        assertEquals(429, last, "more than 20 calls in a moment");
    }

    @Test
    void operatorsPromoteAndSkip() {
        call(pat, "POST", "/admin/drafts", "");
        assertTrue(call(pat, "POST", "/admin/drafts/1/changes", "{\"op\":\"put_customer\",\"name\":\"newco\","
                + "\"plan\":\"gold\",\"perSecond\":9}").text().contains("\"key\":\"new-key-1\""));
        assertTrue(call(pat, "POST", "/admin/drafts/1/publish", "").text().contains("the first group"));
        assertEquals(409, call(pat, "POST", "/admin/promote", "{\"version\":1}").status());
        assertEquals(200, call(pat, "POST", "/admin/promote", "{\"version\":2}").status());
        assertEquals(409, call(pat, "POST", "/admin/promote", "{\"version\":2}").status());
        assertEquals(200, call(pat, "POST", "/admin/skip", "{\"to\":50}").status());
        assertTrue(call(pat, "POST", "/admin/rollback", "{\"to\":1,\"expected\":2}").text().contains("\"version\":51"));
        String settings = call(pat, "GET", "/admin/settings", "").text();
        assertFalse(settings.contains(Hashing.sha256Hex("new-key-1")), "hashes of keys are nobody's business");
        assertEquals(404, call(pat, "POST", "/admin/rollback", "{\"to\":40,\"expected\":51}").status());
    }

    @Test
    void theAuditLogForgetsTheOldestLines() {
        for (int i = 0; i < 1_005; i++) {
            audit.add("x", "call " + i, "ok");
        }
        assertEquals(1_000, audit.entries().size());
        assertEquals("call 5", audit.entries().getFirst().what());
    }

    // ---- drafts ---------------------------------------------------------------------------------

    private String change(long draft, Object... fields) {
        return service.change(draft, Json.map(fields));
    }

    @Test
    void aDraftTakesEveryKindOfChange() {
        long d = service.draft();
        assertNull(change(d, "op", "put_backend", "name", "search", "addresses", "s-1:80,s-2:80"));
        change(d, "op", "set_switch", "name", "beta", "on", true);
        change(d, "op", "put_route", "prefix", "/search", "backend", "search", "onlyIf", "beta");
        change(d, "op", "put_route", "prefix", "/find", "backend", "search");
        String key = change(d, "op", "put_customer", "name", "newco", "plan", "gold", "perSecond", 9L, "expiresAt",
                World.START + 5_000);
        assertEquals("new-key-1", key);
        assertNull(change(d, "op", "put_customer", "name", "newco", "plan", "gold", "perSecond", 10L),
                "a customer that is there keeps the key");
        assertEquals(List.of(), service.problems(d));
        assertEquals(2, service.publish(d, false, true, "pat", ""));
        Customer newco = w.db.newest().settings().customer("newco");
        assertEquals(Hashing.sha256Hex(key), newco.key().hash());
        assertEquals(10, newco.perSecond());

        long e = service.draft();
        assertEquals("new-key-2", change(e, "op", "new_key", "name", "newco", "keepOldMs", 60_000L));
        service.publish(e, false, true, "pat", "");
        newco = w.db.newest().settings().customer("newco");
        assertEquals(Hashing.sha256Hex("new-key-2"), newco.key().hash());
        assertEquals(Hashing.sha256Hex(key), newco.oldKey().hash());
        assertEquals(World.START + 60_000, newco.oldKey().expiresAt());

        long f = service.draft();
        change(f, "op", "new_key", "name", "newco", "keepOldMs", 0L);
        change(f, "op", "remove_route", "prefix", "/search");
        change(f, "op", "remove_route", "prefix", "/find");
        change(f, "op", "remove_backend", "name", "search");
        change(f, "op", "remove_switch", "name", "beta");
        change(f, "op", "remove_customer", "name", "c-1");
        service.publish(f, false, true, "pat", "");
        assertNull(w.db.newest().settings().customer("newco").oldKey());
        assertNull(w.db.newest().settings().customer("c-1"));
        assertEquals(3, w.db.newest().settings().backends().size());
    }

    @Test
    void aDraftRefusesNonsense() {
        long d = service.draft();
        rejected(400, "bad_request", () -> change(d, "op", "explode", "name", "x"));
        rejected(400, "bad_request", () -> change(d, "name", "x"));
        rejected(400, "bad_request", () -> change(d, "op", "set_switch", "name", "x", "on", "yes"));
        rejected(404, "unknown_customer", () -> change(d, "op", "new_key", "name", "nobody", "keepOldMs", 1L));
        change(d, "op", "put_customer", "name", "c-1", "plan", "gold", "perSecond", Long.MAX_VALUE);
        change(d, "op", "put_route", "prefix", "/x", "backend", "nowhere");
        rejected(422, "invalid", () -> service.publish(d, false, false, "pat", ""));
        assertEquals(2, service.problems(d).size());
        assertEquals(1, w.db.newest().number(), "nothing was published");
    }

    @Test
    void aFullFileIsSaidAtOnce() {
        long d = service.draft();
        for (int i = 0; i < 180; i++) {
            assertNotNull(change(d, "op", "put_customer", "name", "n-" + i, "plan", "basic", "perSecond", 1L));
        }
        rejected(422, "full", () -> change(d, "op", "put_customer", "name", "one-more", "plan", "basic", "perSecond",
                1L));
        assertEquals(List.of(), service.problems(d), "the draft is as it was before");
    }

    @Test
    void aBigDeletionNeedsAConfirmation() {
        long d = service.draft();
        for (int i = 1; i <= 11; i++) {
            change(d, "op", "remove_customer", "name", "c-" + i);
        }
        rejected(422, "big_deletion", () -> service.publish(d, false, true, "pat", ""));
        service.publish(d, true, true, "pat", "");
        assertEquals(2, w.db.newest().bigDeletionAt());
        long e = service.draft();
        service.publish(e, true, true, "pat", "");
        assertEquals(2, w.db.newest().bigDeletionAt(), "a confirmation without a deletion opens no door");
    }

    @Test
    void theSecondOfTwoEditorsIsTold() {
        long a = service.draft();
        long b = service.draft();
        service.publish(a, false, true, "pat", "");
        rejected(409, "stale", () -> service.publish(b, false, true, "pat", ""));
        rejected(404, "unknown_draft", () -> service.publish(a, false, true, "pat", ""));
    }

    @Test
    void forgottenDraftsDoNotPileUp() {
        long first = service.draft();
        long last = first;
        for (int i = 0; i < 100; i++) {
            last = service.draft();
        }
        rejected(404, "unknown_draft", () -> service.problems(first));
        assertEquals(List.of(), service.problems(last));
    }

    // ---- the database ---------------------------------------------------------------------------

    @Test
    void onlyOneVersionIsTriedOutAtATime() {
        w.db.commit(1, World.shop(21), false, false, "pat", "");
        assertEquals(2, w.db.wanted(Group.FIRST).number());
        assertEquals(1, w.db.wanted(Group.REST).number());
        rejected(409, "release_running", () -> w.db.commit(2, World.shop(22), false, false, "pat", ""));
        w.db.commit(2, World.shop(20), false, true, "pat", "back");
        assertEquals(3, w.db.wanted(Group.REST).number());
        assertTrue(w.db.tryingOutSince().isEmpty());
    }

    @Test
    void oldVersionsAreForgotten() {
        for (int i = 0; i < 120; i++) {
            w.commit(World.shop(20 + i % 2));
        }
        assertEquals(100, w.db.all().size());
        rejected(404, "unknown_version", () -> w.db.version(5));
        assertEquals(121, w.db.wanted(Group.REST).number());
    }

    @Test
    void aLeaseHasOneHolderAndANumber() {
        SettingsDatabase.Lease a = w.db.lease("a", 1_000).orElseThrow();
        assertEquals(new SettingsDatabase.Lease(1, World.START + 1_000), a);
        assertTrue(w.db.lease("b", 1_000).isEmpty());
        w.clock.advance(600);
        assertEquals(1, w.db.lease("a", 1_000).orElseThrow().term(), "keeping it is not a new term");
        w.clock.advance(1_000);
        assertEquals(2, w.db.lease("b", 1_000).orElseThrow().term());
        assertTrue(w.db.lease("a", 1_000).isEmpty());
    }

    // ---- publishers -----------------------------------------------------------------------------

    private Pointer pointer(Group g) throws StoreException {
        return Pointer.parse(w.store.get(Pointer.name(g)).orElseThrow().bytes()).orElseThrow();
    }

    @Test
    void aPublisherWritesEveryRoundAndCleansUp() throws StoreException {
        Publisher p = w.publisher("a", StepHook.none());
        for (int i = 1; i <= 8; i++) {
            assertEquals(Publisher.Outcome.PUBLISHED, p.cycle());
            assertEquals(i, pointer(Group.REST).cycle(), "also when nothing has changed");
        }
        assertEquals(1, pointer(Group.REST).version());
        assertEquals(5, w.store.list("settings-rest-").size());
        assertEquals(5, w.store.list("settings-first-").size());
        assertTrue(w.store.list("settings-rest-").contains(pointer(Group.REST).object()));
        assertEquals(Map.of(Publisher.Outcome.PUBLISHED, 8L), p.outcomes());
    }

    @Test
    void onlyOnePublisherWorks() throws StoreException {
        Publisher a = w.publisher("a", StepHook.none());
        Publisher b = w.publisher("b", StepHook.none());
        a.cycle();
        assertEquals(Publisher.Outcome.STANDBY, b.cycle());
        w.clock.advance(60_000);
        assertEquals(Publisher.Outcome.PUBLISHED, b.cycle());
        assertEquals(2, pointer(Group.REST).term());
        assertEquals(Publisher.Outcome.STANDBY, a.cycle());
    }

    @Test
    void aSleeperThatReadsTheNewPointerStopsAtItsTerm() {
        Publisher b = w.publisher("b", StepHook.none());
        Publisher a = w.publisher("a", step -> {
            if (step.equals("the lease is checked")) {
                w.clock.advance(60_000);
                b.cycle();
            }
        });
        assertEquals(Publisher.Outcome.OVERTAKEN, a.cycle());
    }

    @Test
    void aDatabaseFromABackupIsNoticed() {
        w.commit(World.shop(21));
        w.commit(World.shop(22));
        Publisher p = w.publisher("a", StepHook.none());
        p.cycle();
        // The database is lost and comes back from a backup, at version 1. The store is at 3.
        SettingsDatabase restored = new SettingsDatabase(World.shop(20), w.clock);
        Publisher q = new Publisher("b", restored, w.store, w.layout, w.key, w.clock, 1_000, StepHook.none());
        restored.lease("c", 0);
        assertEquals(Publisher.Outcome.DATABASE_BEHIND, q.cycle());
        restored.skipTo(3);
        restored.commit(1, World.shop(20), false, true, "pat", "after the restore");
        assertEquals(4, restored.newest().number());
        assertEquals(Publisher.Outcome.PUBLISHED, q.cycle());
    }

    @Test
    void aStoreThatIsAwayAndADamagedPointer() throws StoreException {
        Publisher p = w.publisher("a", StepHook.none());
        w.store.setDown(true);
        assertEquals(Publisher.Outcome.STORE_DOWN, p.cycle());
        w.store.setDown(false);
        w.store.put(Pointer.name(Group.REST), new byte[] {1, 2, 3});
        assertEquals(Publisher.Outcome.PUBLISHED, p.cycle());
        assertEquals(160, w.store.get(Pointer.name(Group.REST)).orElseThrow().bytes().length);
    }

    // ---- reports and the rollout ----------------------------------------------------------------

    private final Rollout rollout = new Rollout(w.db, service, new Fleet(w.store), audit, w.clock,
            new Rollout.Rule(60_000, 100, 5, 0.05));

    private void report(String server, Group group, long version, long requests, long failed) throws StoreException {
        w.store.put(Report.PREFIX + server, new Report(server, group, version, requests, failed, "", 0).text()
                .getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void aGoodVersionIsPromotedAfterItsTime() throws StoreException {
        assertEquals(Rollout.Step.NOTHING_TO_DO, rollout.step());
        w.db.commit(1, World.shop(21), false, false, "pat", "");
        assertEquals(Rollout.Step.WAITING, rollout.step(), "no reports, no decision");
        report("a", Group.FIRST, 1, 9_000, 0);
        report("b", Group.REST, 1, 9_000, 0);
        w.clock.advance(60_000);
        assertEquals(Rollout.Step.WAITING, rollout.step(), "the first group still has the old version");
        report("a", Group.FIRST, 2, 99, 0);
        assertEquals(Rollout.Step.WAITING, rollout.step(), "too few requests prove nothing");
        report("a", Group.FIRST, 2, 100, 4);
        assertEquals(Rollout.Step.PROMOTED, rollout.step());
        assertEquals(2, w.db.wanted(Group.REST).number());
    }

    @Test
    void aBadVersionIsTakenBackAtOnce() throws StoreException {
        w.db.commit(1, World.shop(21), false, false, "pat", "");
        report("a", Group.FIRST, 2, 100, 14);
        report("b", Group.REST, 1, 100, 10);
        assertEquals(Rollout.Step.WAITING, rollout.step(), "14% are not much worse than 10%");
        report("a", Group.FIRST, 2, 100, 16);
        assertEquals(Rollout.Step.ROLLED_BACK, rollout.step(), "without waiting for the minute");
        assertEquals(3, w.db.wanted(Group.FIRST).number());
        assertEquals(World.shop(20), w.db.newest().settings());
        assertEquals("rollout", w.db.newest().author());
    }

    @Test
    void anOperatorWhoIsFasterThanTheRolloutWins() throws StoreException {
        w.db.commit(1, World.shop(21), false, false, "pat", "");
        report("a", Group.FIRST, 2, 100, 100);
        // The operator acts while the controller reads the reports.
        Fleet slow = new Fleet(new HookedStore(w.store, () -> w.db.promote(2)));
        Rollout raced = new Rollout(w.db, service, slow, audit, w.clock, new Rollout.Rule(0, 1, 500, 0.05));
        assertEquals(Rollout.Step.WAITING, raced.step());
        assertEquals("stale", audit.entries().getLast().outcome());
        assertEquals(Rollout.Step.NOTHING_TO_DO, raced.step());
    }

    /** Lets something happen when somebody lists the objects. */
    private record HookedStore(ObjectStore store, Runnable now) implements ObjectStore {
        @Override
        public Optional<StoredObject> get(String name) throws StoreException {
            return store.get(name);
        }

        @Override
        public void put(String name, byte[] bytes) throws StoreException {
            store.put(name, bytes);
        }

        @Override
        public boolean putIf(String name, byte[] bytes, String tag) throws StoreException {
            now.run();
            return store.putIf(name, bytes, tag);
        }

        @Override
        public List<String> list(String prefix) throws StoreException {
            now.run();
            return store.list(prefix);
        }

        @Override
        public void delete(String name) throws StoreException {
            store.delete(name);
        }
    }

    // ---- the stop list tool ---------------------------------------------------------------------

    private StopListTool tool(ObjectStore store) {
        return new StopListTool(store, w.stopListKey, w.clock, w.checks(Group.REST));
    }

    private Set<String> stopped() throws Exception {
        return StopList.check(w.store.get(StopListTool.OBJECT).orElseThrow().bytes(), new TrustedKeys(
                w.stopListKey.publicKey()), null).hashes();
    }

    @Test
    void theToolFindsTheKeysOfACustomerInThePublishedFile() throws Exception {
        StopListTool tool = tool(w.store);
        rejected(503, "no_settings", () -> tool.stopCustomer("c-1"));
        long d = service.draft();
        change(d, "op", "new_key", "name", "c-1", "keepOldMs", 60_000L);
        service.publish(d, false, true, "pat", "");
        w.publisher("a", StepHook.none()).cycle();
        assertEquals(1, tool.stopCustomer("c-1"));
        assertEquals(Set.of(Hashing.sha256Hex("new-key-1"), Hashing.sha256Hex(World.keyOf("c-1"))), stopped());
        assertEquals(2, tool.stopCustomer("c-2"));
        assertEquals(3, stopped().size());
        assertEquals(3, tool.allowCustomer("c-1"));
        assertEquals(Set.of(Hashing.sha256Hex(World.keyOf("c-2"))), stopped());
        rejected(404, "unknown_customer", () -> tool.stopCustomer("nobody"));
    }

    @Test
    void theToolSaysWhyItCannotStopAKey() throws StoreException {
        StopListTool tool = tool(w.store);
        w.store.setDown(true);
        rejected(503, "store", () -> tool.stopKey("x"));
        rejected(503, "no_settings", () -> tool.stopCustomer("c-1"));
        w.store.setDown(false);
        w.store.put(StopListTool.OBJECT, new byte[10]);
        rejected(503, "store", () -> tool.stopKey("x"));
        w.store.delete(StopListTool.OBJECT);
        for (int i = 0; i < 3; i++) {
            tool.stopKey("k" + i);
        }
        int[] n = {0};
        rejected(409, "busy", () -> tool(new HookedStore(w.store, () -> tool.stopKey("other-" + ++n[0])))
                .stopKey("x"));
        assertEquals(5, n[0], "five attempts");
    }

    @Test
    void theStopListHasALimit() throws StoreException {
        Set<String> full = new HashSet<>();
        for (int i = 0; i < StopList.SLOTS; i++) {
            full.add(Hashing.sha256Hex("k" + i));
        }
        w.store.put(StopListTool.OBJECT, StopList.write(1, 0, full, w.stopListKey).bytes());
        StopListTool tool = tool(w.store);
        assertEquals(2, tool.stopKey("k1"), "one that is on it already still fits");
        rejected(422, "full", () -> tool.stopKey("one more"));
    }
}
