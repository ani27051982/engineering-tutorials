package shared;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.controlplane.control.Pointer;
import com.tutorials.controlplane.control.Publisher;
import com.tutorials.controlplane.control.Rejected;
import com.tutorials.controlplane.control.SettingsDatabase;
import com.tutorials.controlplane.data.Agent;
import com.tutorials.controlplane.data.FileDisk;
import com.tutorials.controlplane.data.Live;
import com.tutorials.controlplane.examples.CarelessStore;
import com.tutorials.controlplane.examples.World;
import com.tutorials.controlplane.settings.Check;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.Settings;
import com.tutorials.controlplane.settings.SettingsFile;
import com.tutorials.controlplane.settings.TrustedKeys;
import com.tutorials.controlplane.store.ObjectStore;
import com.tutorials.controlplane.store.StoreException;
import com.tutorials.controlplane.store.StoredObject;
import com.tutorials.controlplane.support.CrashPlan;
import com.tutorials.controlplane.support.SimulatedCrash;
import com.tutorials.controlplane.support.StepHook;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

/**
 * One random history of the whole system: changes, publishes, crashes after any step, publishers
 * that fall asleep and wake up too late, damaged and outdated reads, lost disks, an absent store.
 * After every step the invariants are checked:
 *
 * <ul>
 * <li>a server serves only complete versions that were meant for its group;
 * <li>it never goes back, not even across a restart, as long as it has its disk;
 * <li>the pointers in the store never go back;
 * <li>once the faults have stopped, two rounds are enough for everybody to have the newest version.
 * </ul>
 *
 * The random numbers come from the seed, and two publishers "at the same time" are one that runs
 * inside a step of the other. So every history is the same each time.
 *
 * @author Animesh Kumar Dubey
 */
public final class History {

    private static final Layout LAYOUT = new Layout(8, 16, 40, 8);
    private static final int STEPS = 50;

    /** Sees the store as it was at some moment in the past, for one round. */
    private static final class Replay implements ObjectStore {
        private final ObjectStore store;
        private Map<String, StoredObject> past;

        Replay(ObjectStore store) {
            this.store = store;
        }

        @Override
        public Optional<StoredObject> get(String name) throws StoreException {
            return past == null ? store.get(name) : Optional.ofNullable(past.get(name));
        }

        @Override
        public void put(String name, byte[] bytes) throws StoreException {
            store.put(name, bytes);
        }

        @Override
        public boolean putIf(String name, byte[] bytes, String tag) throws StoreException {
            return store.putIf(name, bytes, tag);
        }

        @Override
        public List<String> list(String prefix) throws StoreException {
            return store.list(prefix);
        }

        @Override
        public void delete(String name) throws StoreException {
            store.delete(name);
        }
    }

    private final class Server {
        private final Group group;
        private final Path dir;
        private final byte[] image;
        private StepHook hook = StepHook.none();
        private Agent agent;
        private long floor;

        Server(int i, Path root) throws IOException {
            group = i == 0 ? Group.FIRST : Group.REST;
            dir = Files.createDirectories(root.resolve("server-" + i));
            image = SettingsFile.write(LAYOUT, group, 1, w.clock.nowMs(), 0, w.db.newest().settings(), w.key).bytes();
            restart();
        }

        void restart() {
            hook = StepHook.none();
            agent = new Agent(new Agent.Config("server", new FileDisk(dir, step -> hook.after(step)),
                    World.ROUND_MS, image, w.checks(group).without(missing), new TrustedKeys(
                            w.stopListKey.publicKey())), reads, w.clock, random, step -> hook.after(step));
            agent.start();
        }
    }

    private final Random random;
    private final World w = new World(LAYOUT, World.shop(12));
    private final Set<Check> missing;
    private final ObjectStore writes;
    private final Replay reads = new Replay(w.store);
    private final List<Server> servers = new ArrayList<>();
    private final List<String> publishers = new ArrayList<>(List.of("a-0", "b-0"));
    private final Map<Long, Settings> all = new HashMap<>();
    private final Map<Group, Set<Long>> meantFor = new EnumMap<>(Group.class);
    private final Map<Group, Long> pointerFloor = new EnumMap<>(Group.class);
    private Map<String, StoredObject> past;
    private boolean down;
    private int names;
    private int crashes;

    /**
     * Prepares a history.
     *
     * @param seed    decides about everything that happens
     * @param dir     an empty folder for the disks
     * @param careful false for a store without compare-and-set
     * @param missing checks that the servers leave out
     * @throws IOException if the folder cannot be used
     */
    public History(long seed, Path dir, boolean careful, Set<Check> missing) throws IOException {
        this.random = new Random(seed);
        this.missing = missing;
        this.writes = careful ? w.store : new CarelessStore(w.store);
        remember();
        for (int i = 0; i < 3; i++) {
            servers.add(new Server(i, dir));
        }
    }

    private void remember() {
        SettingsDatabase.Version newest = w.db.newest();
        all.put(newest.number(), newest.settings());
        for (Group g : Group.values()) {
            meantFor.computeIfAbsent(g, x -> new HashSet<>()).add(w.db.wanted(g).number());
        }
    }

    private Publisher publisher(int i, StepHook hook) {
        return new Publisher(publishers.get(i), w.db, writes, LAYOUT, w.key, w.clock, 3 * World.ROUND_MS, hook);
    }

    /**
     * Plays the history.
     *
     * @return how many processes have crashed on the way
     * @throws Exception if an invariant is broken, or a file cannot be used
     */
    public int play() throws Exception {
        for (int i = 0; i < STEPS; i++) {
            step(random.nextInt(14));
            invariants("step " + i);
        }
        // No more faults. The lease of a dead publisher may still have to run out.
        down = false;
        w.store.setDown(false);
        w.clock.advance(4 * World.ROUND_MS);
        remember();
        for (int round = 0; round < 2; round++) {
            publisher(0, StepHook.none()).cycle();
            publisher(1, StepHook.none()).cycle();
            servers.forEach(s -> s.agent.poll());
            invariants("the end");
        }
        for (Server s : servers) {
            assertEquals(w.db.wanted(s.group).number(), s.agent.live().version(), "everybody has the newest version");
        }
        return crashes;
    }

    private void step(int what) throws Exception {
        Server s = servers.get(random.nextInt(servers.size()));
        int p = random.nextInt(2);
        switch (what) {
            case 0, 1 -> change();
            case 2, 3 -> publisher(p, StepHook.none()).cycle();
            case 4 -> crashWhilePublishing(p);
            case 5 -> sleepWhilePublishing(p);
            case 6, 7 -> s.agent.poll();
            case 8 -> crashWhileSaving(s);
            case 9 -> {
                w.store.damageReads(bytes -> {
                    bytes[random.nextInt(bytes.length)] ^= (byte) (1 << random.nextInt(8));
                    return random.nextBoolean() ? bytes : Arrays.copyOf(bytes, random.nextInt(bytes.length));
                });
                s.agent.poll();
                w.store.damageReads(bytes -> bytes);
            }
            case 10 -> readThePast(s);
            case 11 -> s.restart();
            case 12 -> loseTheDisk(s);
            default -> {
                down = random.nextInt(3) == 0;
                w.store.setDown(down);
                w.clock.advance(random.nextInt((int) (4 * World.ROUND_MS)));
            }
        }
    }

    private void change() {
        SettingsDatabase.Version newest = w.db.newest();
        String name = "n-" + random.nextInt(20);
        Settings next = newest.settings().withCustomer(name, newest.settings().customer(name) == null
                ? World.customer(name) : null);
        try {
            switch (random.nextInt(4)) {
                case 0 -> w.db.promote(newest.number());
                case 1 -> w.db.commit(newest.number(), next, false, true, "x", "");
                default -> w.db.commit(newest.number(), next, false, false, "x", "");
            }
        } catch (Rejected e) {
            // Nothing to promote, or a version is still being tried out.
            assertEquals(409, e.status());
        }
        remember();
    }

    private void crashWhilePublishing(int p) {
        CrashPlan crash = new CrashPlan(1 + random.nextInt(14));
        w.store.setHook(crash);
        try {
            publisher(p, crash).cycle();
        } catch (SimulatedCrash dead) {
            crashes++;
            publishers.set(p, "p-" + ++names);
        }
        w.store.setHook(StepHook.none());
    }

    /** The publisher stops at some step for longer than its lease. The other one has all the time it wants. */
    private void sleepWhilePublishing(int p) {
        int at = 1 + random.nextInt(8);
        int[] step = {0};
        publisher(p, name -> {
            if (++step[0] == at) {
                w.clock.advance(4 * World.ROUND_MS);
                change();
                publisher(1 - p, StepHook.none()).cycle();
                // Looked at right now: the sleeper may cover up what the other one has done.
                pointers("while a publisher slept");
            }
        }).cycle();
    }

    private void crashWhileSaving(Server s) {
        s.hook = new CrashPlan(1 + random.nextInt(4));
        try {
            s.agent.poll();
            s.hook = StepHook.none();
        } catch (SimulatedCrash dead) {
            crashes++;
            invariant(s, "before the crash");
            // Without the store, only the disk knows what this server has served.
            w.store.setDown(random.nextBoolean());
            s.restart();
            w.store.setDown(down);
        }
    }

    /** Somebody, or a slow copy of the store, shows this server an old pointer with its old file. */
    private void readThePast(Server s) throws StoreException {
        if (past != null) {
            reads.past = past;
            s.agent.poll();
            reads.past = null;
        }
        w.store.setDown(false);
        past = new HashMap<>();
        for (String name : w.store.list("")) {
            past.put(name, w.store.get(name).orElseThrow());
        }
        w.store.setDown(down);
    }

    private void loseTheDisk(Server s) throws IOException {
        Path file = s.dir.resolve(Agent.SETTINGS);
        if (Files.exists(file) && random.nextBoolean()) {
            byte[] bytes = Files.readAllBytes(file);
            bytes[random.nextInt(bytes.length)] ^= 1;
            Files.write(file, bytes);
        } else {
            Files.deleteIfExists(file);
        }
        // Without its disk it is a new server, and may begin with what is in the image.
        s.floor = 0;
        s.restart();
    }

    private void invariant(Server s, String when) {
        Live live = s.agent.live();
        long version = live.version();
        assertEquals(all.get(version), live.file().settings(), when + ": not the published content of " + version);
        assertTrue(meantFor.get(s.group).contains(version), when + ": " + version + " was never meant for " + s.group);
        assertTrue(version >= s.floor, when + ": a server went back from " + s.floor + " to " + version);
        s.floor = version;
    }

    private void invariants(String when) {
        servers.forEach(s -> invariant(s, when));
        pointers(when);
    }

    private void pointers(String when) {
        w.store.setDown(false);
        for (Group g : Group.values()) {
            long now = pointer(g);
            assertTrue(now >= pointerFloor.getOrDefault(g, 0L), when + ": the pointer of " + g + " went back to "
                    + now);
            pointerFloor.put(g, now);
        }
        w.store.setDown(down);
    }

    private long pointer(Group g) {
        try {
            return w.store.get(Pointer.name(g)).flatMap(o -> Pointer.parse(o.bytes())).map(Pointer::version)
                    .orElse(0L);
        } catch (StoreException e) {
            throw new IllegalStateException(e);
        }
    }
}
