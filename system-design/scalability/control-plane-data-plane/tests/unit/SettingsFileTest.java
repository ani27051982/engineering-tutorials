package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.controlplane.examples.World;
import com.tutorials.controlplane.settings.ApiKey;
import com.tutorials.controlplane.settings.Backend;
import com.tutorials.controlplane.settings.Check;
import com.tutorials.controlplane.settings.Customer;
import com.tutorials.controlplane.settings.FeatureSwitch;
import com.tutorials.controlplane.settings.FileChecks;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.Refused;
import com.tutorials.controlplane.settings.Route;
import com.tutorials.controlplane.settings.Rules;
import com.tutorials.controlplane.settings.Settings;
import com.tutorials.controlplane.settings.SettingsFile;
import com.tutorials.controlplane.settings.SigningKey;
import com.tutorials.controlplane.settings.StopList;
import com.tutorials.controlplane.settings.TrustedKeys;
import com.tutorials.controlplane.support.Hashing;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The bytes of the files, and every reason to refuse one.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SettingsFileTest {

    private static final Layout LAYOUT = Layout.small();
    private final SigningKey key = SigningKey.generate();
    private final FileChecks checks = new FileChecks(LAYOUT, new TrustedKeys(key.publicKey()), Group.REST);

    private SettingsFile file(long version, Settings s) {
        return SettingsFile.write(LAYOUT, Group.REST, version, 1_000, 0, s, key);
    }

    private Refused refused(Check check, byte[] bytes, SettingsFile current) {
        Refused e = assertThrows(Refused.class, () -> checks.check(bytes, current));
        assertEquals(check, e.check(), e.getMessage());
        return e;
    }

    /** Computes the hash again, as anybody can. */
    private static byte[] hashed(byte[] bytes) {
        byte[] digest = Hashing.sha256(bytes, bytes.length - 96);
        System.arraycopy(digest, 0, bytes, bytes.length - 96, 32);
        return bytes;
    }

    @Test
    void whatIsWrittenIsReadAgain() throws Refused {
        ApiKey old = new ApiKey(Hashing.sha256Hex("old"), 1_767_600_000_999L);
        assertEquals(1_767_600_000_000L, old.expiresAt(), "whole seconds, as in the file");
        Settings s = World.shop(3).withCustomer("acme", new Customer("acme", "gold", 70, new ApiKey(
                Hashing.sha256Hex("new"), 0), old)).withSwitch("beta", new FeatureSwitch("beta", true));
        SettingsFile written = SettingsFile.write(LAYOUT, Group.FIRST, 7, 1_234, 5, s, key);
        SettingsFile read = new FileChecks(LAYOUT, new TrustedKeys(key.publicKey()), Group.FIRST)
                .check(written.bytes(), null);
        assertEquals(s, read.settings());
        assertEquals(List.of(7L, 1_234L, 5L), List.of(read.version(), read.writtenAt(), read.bigDeletionAt()));
        assertEquals(Group.FIRST, read.group());
        assertEquals(3 + 4 + 4 + 2, s.entries());
    }

    @Test
    void theHeaderHasTheBytesOfTheReadme() {
        byte[] bytes = file(7, World.shop(3)).bytes();
        ByteBuffer b = ByteBuffer.wrap(bytes);
        assertEquals("SETTINGS", new String(bytes, 0, 8, StandardCharsets.US_ASCII));
        assertEquals(1, b.getInt(8));
        assertEquals(LAYOUT.fileSize(), b.getInt(12));
        assertEquals(7, b.getLong(16));
        assertEquals(1_000, b.getLong(24));
        assertEquals("rest", new String(bytes, 40, 4, StandardCharsets.US_ASCII));
        assertEquals(List.of(3, 4, 3, 1), List.of(b.getInt(64), b.getInt(68), b.getInt(72), b.getInt(76)));
        assertEquals("catalog", new String(bytes, 128, 7, StandardCharsets.US_ASCII));
    }

    @Test
    void theSizeNeverChanges() {
        Layout standard = Layout.standard();
        assertEquals(1_308_896, standard.fileSize());
        assertEquals(10_256, standard.slots());
        assertEquals(file(1, World.shop(1)).bytes().length, file(1, World.shop(200)).bytes().length);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> file(1, World.shop(201)));
        assertEquals("201 customers, the file has room for 200", e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> file(1, World.shop(1).withSwitch("x", new FeatureSwitch(
                "x".repeat(33), true))));
    }

    @Test
    void otherFilesAreNotSettings() {
        byte[] good = file(1, World.shop(3)).bytes();
        refused(Check.FORMAT, new byte[0], null);
        refused(Check.FORMAT, Arrays.copyOf(good, good.length + 1), null);
        for (int at : new int[] {0, 11, 15}) { // the kind, the format, the length
            byte[] other = good.clone();
            other[at]++;
            refused(Check.FORMAT, other, null);
        }
        byte[] stop = StopList.write(1, 0, Set.of(), key).bytes();
        refused(Check.FORMAT, Arrays.copyOf(stop, good.length), null);
    }

    @Test
    void aHashThatFitsIsNotASignature() {
        byte[] changed = file(1, World.shop(3)).bytes();
        changed[16 + 7] = 9; // version 9
        refused(Check.CHECKSUM, changed, null);
        refused(Check.SIGNATURE, hashed(changed), null);
        byte[] noise = file(1, World.shop(3)).bytes();
        Arrays.fill(noise, noise.length - 64, noise.length, (byte) 0xff);
        refused(Check.SIGNATURE, noise, null);
    }

    @Test
    void aSigningKeyCanBeChangedInThreeSteps() throws Refused {
        SigningKey next = SigningKey.generate();
        byte[] old = file(1, World.shop(3)).bytes();
        byte[] signedWithNext = SettingsFile.write(LAYOUT, Group.REST, 2, 0, 0, World.shop(3), next).bytes();
        refused(Check.SIGNATURE, signedWithNext, null);
        FileChecks both = new FileChecks(LAYOUT, new TrustedKeys(key.publicKey(), next.publicKey()), Group.REST);
        assertEquals(1, both.check(old, null).version());
        assertEquals(2, both.check(signedWithNext, null).version());
        FileChecks onlyNext = new FileChecks(LAYOUT, new TrustedKeys(next.publicKey()), Group.REST);
        assertThrows(Refused.class, () -> onlyNext.check(old, null));
    }

    @Test
    void theVersionNeverGoesBackAndOneNumberHasOneContent() throws Refused {
        SettingsFile now = file(5, World.shop(3));
        refused(Check.VERSION, file(4, World.shop(3)).bytes(), now);
        Refused e = refused(Check.VERSION, file(5, World.shop(4)).bytes(), now);
        assertEquals("version 5 with other content than before", e.getMessage());
        assertEquals(5, checks.check(file(5, World.shop(3)).bytes(), now).version());
        assertEquals(6, checks.check(file(6, World.shop(4)).bytes(), now).version());
    }

    @Test
    void countsThatDoNotFitAreRefused() {
        for (int used : new int[] {-1, 2, 201}) {
            byte[] bytes = file(1, World.shop(3)).bytes();
            ByteBuffer.wrap(bytes).putInt(72, used);
            FileChecks unsigned = checks.without(EnumSet.of(Check.SIGNATURE, Check.CHECKSUM));
            assertEquals(Check.SCHEMA, assertThrows(Refused.class, () -> unsigned.check(bytes, null)).check(),
                    "used " + used);
        }
    }

    @Test
    void aCountThatHidesEntriesIsRefused() {
        byte[] bytes = file(1, World.shop(3)).bytes();
        ByteBuffer.wrap(bytes).putInt(76, -1); // one switch, and the header says that there are fewer than none
        FileChecks unsigned = checks.without(EnumSet.of(Check.SIGNATURE, Check.CHECKSUM, Check.REFERENCES));
        assertEquals("the slots hold something that does not belong there",
                assertThrows(Refused.class, () -> unsigned.check(bytes, null)).getMessage());
    }

    @Test
    void halfOfTheCustomersOrRoutesAreNotGoneByAccident() throws Refused {
        SettingsFile now = file(5, World.shop(20));
        checks.check(file(6, World.shop(10)).bytes(), now);
        assertEquals("only 9 of 20 customers are left", refused(Check.SHRUNK, file(6, World.shop(9)).bytes(), now)
                .getMessage());
        byte[] confirmed = SettingsFile.write(LAYOUT, Group.REST, 6, 0, 6, World.shop(9), key).bytes();
        assertEquals(6, checks.check(confirmed, now).version());
        byte[] longAgo = SettingsFile.write(LAYOUT, Group.REST, 6, 0, 5, World.shop(9), key).bytes();
        refused(Check.SHRUNK, longAgo, now);

        Settings many = World.shop(3);
        for (int i = 0; i < 8; i++) {
            many = many.withRoute("/r" + i, new Route("/r" + i, "catalog", ""));
        }
        assertEquals("only 4 of 12 routes are left", Rules.shrunk(many, World.shop(3)));
        assertNull(Rules.shrunk(World.shop(9), World.shop(1)), "small settings may change as they like");
    }

    @Test
    void theRulesFindEveryKindOfProblem() {
        Settings good = World.shop(2);
        assertEquals(List.of(), Rules.schema(good, LAYOUT));
        assertEquals(List.of(), Rules.references(good));
        assertEquals(List.of("there must be at least one backend, one route and one customer"),
                Rules.schema(Settings.empty(), LAYOUT));
        Customer c = World.customer("c-1");
        List<Settings> bad = List.of(
                good.withBackend("x", new Backend("x", List.of())),
                good.withBackend("x", new Backend("x", List.of("a:1", "b:2", "c:3", "d:4"))),
                good.withBackend("x", new Backend("x", List.of("http://a:1"))),
                good.withBackend("X!", new Backend("X!", List.of("a:1"))),
                good.withRoute("/", new Route("/", "catalog", "")),
                good.withRoute("orders", new Route("orders", "catalog", "")),
                good.withRoute("/a", new Route("/" + "a".repeat(64), "catalog", "")),
                good.withCustomer("c-1", new Customer("c-1", "Gold", 1, c.key(), null)),
                good.withCustomer("c-1", new Customer("c-1", "gold", 0, c.key(), null)),
                good.withCustomer("c-1", new Customer("c-1", "gold", 10_001, c.key(), null)),
                good.withCustomer("c-9", new Customer("c-9", "gold", 1, c.key(), null)),
                good.withCustomer("c-9", new Customer("c-9", "gold", 1, World.customer("c-9").key(), c.key())),
                good.withCustomer("c 9", World.customer("c 9")),
                good.withSwitch("a b", new FeatureSwitch("a b", true)));
        for (Settings s : bad) {
            assertEquals(1, Rules.schema(s, LAYOUT).size(), Rules.schema(s, LAYOUT).toString());
        }
        List<Customer> twice = new ArrayList<>(good.customers());
        twice.add(new Customer("c-1", "gold", 1, World.customer("other").key(), null));
        assertEquals(List.of("customer c-1 is there twice"), Rules.schema(new Settings(good.backends(), good.routes(),
                twice, good.switches()), LAYOUT));
        assertEquals(List.of("201 customers, the settings file has room for 200"), Rules.schema(World.shop(201),
                LAYOUT));
        assertEquals(List.of("route /orders leads to the unknown backend x", "route /orders asks for the unknown "
                + "switch y"), Rules.references(good.withRoute("/orders", new Route("/orders", "x", "y"))));
    }

    @Test
    void severalProblemsAreCounted() {
        Settings s = World.shop(2).withBackend("orders", null).withBackend("payments", null);
        assertEquals("route /orders leads to the unknown backend orders, and 1 more",
                refused(Check.REFERENCES, file(1, s).bytes(), null).getMessage());
    }

    @Test
    void settingsAreSortedAndChangedByCopy() {
        Settings s = World.shop(2);
        assertEquals(s, new Settings(s.backends().reversed(), s.routes().reversed(), s.customers().reversed(),
                s.switches()));
        assertNull(s.withCustomer("c-1", null).customer("c-1"));
        assertEquals("c-1", s.customer("c-1").name());
        assertEquals(1, s.withSwitch("gift-cards", new FeatureSwitch("gift-cards", true)).switches().size());
        assertArrayEquals(file(1, s).bytes(), file(1, World.shop(2)).bytes());
    }

    @Test
    void keysEndAndRoutesCoverWholeSegments() {
        assertTrue(new ApiKey("", 0).validAt(Long.MAX_VALUE));
        assertTrue(new ApiKey("", 5_000).validAt(4_999));
        assertFalse(new ApiKey("", 5_000).validAt(5_000));
        Route r = new Route("/orders", "orders", "");
        assertTrue(r.covers("/orders") && r.covers("/orders/7"));
        assertFalse(r.covers("/ordersx") || r.covers("/order"));
    }

    @Test
    void aStopListIsReadAgainAndCheckedLikeTheSettings() throws Refused {
        TrustedKeys trusted = new TrustedKeys(key.publicKey());
        Set<String> hashes = Set.of(Hashing.sha256Hex("a"), Hashing.sha256Hex("b"));
        StopList list = StopList.check(StopList.write(3, 9, hashes, key).bytes(), trusted, null);
        assertEquals(hashes, list.hashes());
        assertEquals(List.of(3L, 9L), List.of(list.version(), list.writtenAt()));
        assertEquals(StopList.FILE_SIZE, list.bytes().length);
        assertEquals(StopList.FILE_SIZE, StopList.write(3, 9, Set.of(), key).bytes().length);

        byte[] older = StopList.write(2, 9, Set.of(), key).bytes();
        assertEquals(Check.VERSION, assertThrows(Refused.class, () -> StopList.check(older, trusted, list)).check());
        byte[] forged = StopList.write(4, 9, Set.of(), SigningKey.generate()).bytes();
        assertEquals(Check.SIGNATURE, assertThrows(Refused.class, () -> StopList.check(forged, trusted, list)).check());

        Set<String> many = new HashSet<>();
        for (int i = 0; i <= StopList.SLOTS; i++) {
            many.add(Hashing.sha256Hex("k" + i));
        }
        assertThrows(IllegalArgumentException.class, () -> StopList.write(4, 9, many, key));
    }
}
