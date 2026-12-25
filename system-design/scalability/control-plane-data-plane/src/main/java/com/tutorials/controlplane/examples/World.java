package com.tutorials.controlplane.examples;

import com.tutorials.controlplane.backend.ShopBackend;
import com.tutorials.controlplane.control.Publisher;
import com.tutorials.controlplane.control.SettingsDatabase;
import com.tutorials.controlplane.data.Agent;
import com.tutorials.controlplane.data.BackendCaller;
import com.tutorials.controlplane.data.DataGateway;
import com.tutorials.controlplane.data.Disk;
import com.tutorials.controlplane.data.HopSigner;
import com.tutorials.controlplane.data.Live;
import com.tutorials.controlplane.data.MemoryDisk;
import com.tutorials.controlplane.http.Http;
import com.tutorials.controlplane.settings.ApiKey;
import com.tutorials.controlplane.settings.Backend;
import com.tutorials.controlplane.settings.Customer;
import com.tutorials.controlplane.settings.FeatureSwitch;
import com.tutorials.controlplane.settings.FileChecks;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.Route;
import com.tutorials.controlplane.settings.Settings;
import com.tutorials.controlplane.settings.SigningKey;
import com.tutorials.controlplane.settings.TrustedKeys;
import com.tutorials.controlplane.store.MemoryObjectStore;
import com.tutorials.controlplane.support.Hashing;
import com.tutorials.controlplane.support.StepHook;
import com.tutorials.controlplane.support.VirtualClock;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The real parts of the system on a virtual clock, with a store, disks and backends in memory.
 * The examples and many tests are built from it.
 *
 * @author Animesh Kumar Dubey
 */
public final class World {

    /** When every example begins: 5 January 2026, 08:00 UTC. */
    public static final long START = 1_767_600_000_000L;
    /** Time between two rounds of the publisher and of the agents. */
    public static final long ROUND_MS = 5_000;

    private static final byte[] HOP_KEY = "a key for the examples, not a secret"
            .getBytes(StandardCharsets.US_ASCII);

    /** One data server without ports and threads. */
    public final class Server {
        /** Keeps the settings. */
        public final Agent agent;
        /** Answers the requests. */
        public final DataGateway gateway;
        private long nextRound;

        Server(Agent agent, Supplier<Live> settings) {
            this.agent = agent;
            this.gateway = new DataGateway(settings, agent::stopped, World.this::callBackend, signer(), clock,
                    World.this::nextId, line -> lastLog = line, 2_000);
        }

        /**
         * Sends a request to this server.
         *
         * @param key    the customer key
         * @param method such as GET
         * @param path   the path
         * @return the answer
         */
        public Http.Reply send(String key, String method, String path) {
            return gateway.handle(new Http.Request(method, path, "", name -> name.equals("Authorization")
                    ? "Bearer " + key : null, new byte[0]));
        }

        /** Makes a round of the agent if its time has come, as its thread would. */
        public void tick() {
            if (clock.nowMs() >= nextRound) {
                agent.poll();
                agent.pollStopList();
                long[] counts = gateway.sinceLastChange();
                agent.report(counts[0], counts[1]);
                nextRound = clock.nowMs() + agent.nextDelayMs();
            }
        }
    }

    /** The clock of everybody. */
    public final VirtualClock clock = new VirtualClock(START);
    /** The object store. */
    public final MemoryObjectStore store;
    /** Signs the settings. */
    public final SigningKey key = SigningKey.generate();
    /** Signs the stop list. */
    public final SigningKey stopListKey = SigningKey.generate();
    /** The slots of the settings file. */
    public final Layout layout;
    /** The settings database. */
    public final SettingsDatabase db;
    /** Addresses of backend servers that do not answer. */
    public final Set<String> deadBackends = new HashSet<>();
    /** The last call that reached a backend. */
    public HopSigner.Call lastCall;
    /** The same call, for whoever wants to play it back. */
    public HopSigner.Call lastRecorded;
    /** Its signature. */
    public String lastSignature;
    /** The last log line of any gateway. */
    public String lastLog;

    private final Map<String, ShopBackend> backends = new HashMap<>();
    private long ids;

    /**
     * Creates a world with a store that answers at once.
     *
     * @param layout  slots of the settings file
     * @param initial version 1
     */
    public World(Layout layout, Settings initial) {
        this(layout, initial, 0, 0);
    }

    /**
     * Creates a world.
     *
     * @param layout    slots of the settings file
     * @param initial   version 1
     * @param callMs    time of a call to the store
     * @param timeoutMs time until a call to a dead store is given up
     */
    public World(Layout layout, Settings initial, long callMs, long timeoutMs) {
        this.layout = layout;
        this.store = new MemoryObjectStore(clock, callMs, timeoutMs);
        this.db = new SettingsDatabase(initial, clock);
        for (String name : List.of("catalog", "orders", "payments")) {
            for (int i = 1; i <= 3; i++) {
                String address = name + "-" + i + ":80";
                backends.put(address, new ShopBackend(name, name + "-" + i, signer(), () -> address));
            }
        }
    }

    /**
     * Settings with the three services of the shop and some customers.
     *
     * @param customers how many; they are called c-1, c-2 and so on
     * @return the settings
     */
    public static Settings shop(int customers) {
        List<Customer> list = new ArrayList<>();
        for (int i = 1; i <= customers; i++) {
            list.add(customer("c-" + i));
        }
        return new Settings(List.of(new Backend("catalog", List.of("catalog-1:80", "catalog-2:80")),
                new Backend("orders", List.of("orders-1:80", "orders-2:80")),
                new Backend("payments", List.of("payments-1:80", "payments-2:80"))),
                List.of(new Route("/catalog", "catalog", ""), new Route("/catalog/gift-cards", "catalog",
                        "gift-cards"), new Route("/orders", "orders", ""), new Route("/payments", "payments", "")),
                list, List.of(new FeatureSwitch("gift-cards", false)));
    }

    /**
     * A customer whose key is {@link #keyOf}.
     *
     * @param name its name
     * @return the customer
     */
    public static Customer customer(String name) {
        return new Customer(name, "basic", 1_000, new ApiKey(Hashing.sha256Hex(keyOf(name)), 0), null);
    }

    /**
     * The key of a customer in the examples. Real keys are random.
     *
     * @param name the customer
     * @return the text of the key
     */
    public static String keyOf(String name) {
        return "key-of-" + name;
    }

    private String nextId() {
        return "id-" + ++ids;
    }

    private HopSigner signer() {
        return new HopSigner(List.of(HOP_KEY), clock);
    }

    private Http.Reply callBackend(String address, HopSigner.Call call, String signature, long timeoutMs)
            throws BackendCaller.Failed {
        if (deadBackends.contains(address)) {
            throw new BackendCaller.Failed(BackendCaller.Why.NOT_SENT, address + " is dead");
        }
        lastCall = call;
        lastRecorded = call;
        lastSignature = signature;
        return backends.get(address).answer(call, signature);
    }

    /**
     * Sends any call to a backend server, past all gateways.
     *
     * @param address   its address
     * @param call      the call
     * @param signature the signature, or null
     * @return the answer
     */
    public Http.Reply straightTo(String address, HopSigner.Call call, String signature) {
        return backends.get(address).answer(call, signature);
    }

    /**
     * A publisher.
     *
     * @param name its name
     * @param hook called after each step
     * @return the publisher
     */
    public Publisher publisher(String name, StepHook hook) {
        return new Publisher(name, db, store, layout, key, clock, 3 * ROUND_MS, hook);
    }

    /**
     * The checks of a server.
     *
     * @param group its group
     * @return all checks
     */
    public FileChecks checks(Group group) {
        return new FileChecks(layout, new TrustedKeys(key.publicKey()), group);
    }

    /**
     * An agent that has not started yet.
     *
     * @param name    name of the server
     * @param checks  its checks
     * @param disk    its disk
     * @param builtIn the file of the release image, or null
     * @return the agent
     */
    public Agent agent(String name, FileChecks checks, Disk disk, byte[] builtIn) {
        return new Agent(new Agent.Config(name, disk, ROUND_MS, builtIn, checks,
                new TrustedKeys(stopListKey.publicKey())), store, clock, new Random(name.hashCode()), StepHook.none());
    }

    /**
     * A data server that serves from the files of its agent.
     *
     * @param agent the agent
     * @return the server
     */
    public Server server(Agent agent) {
        return new Server(agent, agent::live);
    }

    /**
     * A data server that gets its settings in another way.
     *
     * @param settings asked once for every request
     * @return the server
     */
    public Server server(Supplier<Live> settings) {
        return new Server(agent("unused", checks(Group.REST), disk(), null), settings);
    }

    /** @return an empty disk that takes no time */
    public MemoryDisk disk() {
        return new MemoryDisk(clock, 0);
    }

    /**
     * Publishes new settings for all servers.
     *
     * @param settings the content
     * @return the new version
     */
    public long commit(Settings settings) {
        return db.commit(db.newest().number(), settings, false, true, "example", "").number();
    }
}
